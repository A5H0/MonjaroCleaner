package app.mcleaner.privileged

import android.os.SystemClock
import app.mcleaner.core.access.RootCheck
import app.mcleaner.core.access.RootRetry
import app.mcleaner.core.access.RootState
import app.mcleaner.core.i18n.tr
import app.mcleaner.core.log.L
import app.mcleaner.core.model.ShellResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Full mode without Shizuku: asks the unit's root manager once and keeps one helper process ([RootMain]) for all
 * commands. Never asks on its own before the user has turned it on: the first request shows the manager's dialog.
 */
class RootPrivileged(
    /** Path of our own APK: the helper runs its code. */
    private val apk: String,
    private val scope: CoroutineScope,
    paths: List<String> = PATHS,
    private val byHandWaitMs: Long = 60_000,
    private val backgroundWaitMs: Long = 20_000,
    private val now: () -> Long = SystemClock::elapsedRealtime,
    /** Pause before the next background try after so many failed ones; null: give up. */
    private val pause: (Int) -> Long? = RootRetry::pauseMs,
    /** How the last try by hand ended, if it failed: otherwise every start would offer root afresh and hide Shizuku. */
    failedBefore: RootState? = null,
    /** Root is turned on, but the background tries have ended without it. */
    private val onGaveUp: () -> Unit = {},
    /** Called each time root has been checked and works. */
    private val onReady: () -> Unit,
) : Privileged {
    /** The debug builds' own binary is for the shell only: what MCleaner may not run does not count. */
    private val binaries = paths.map(::File).filter { it.canExecute() }.distinctBy { runCatching { it.canonicalPath }.getOrDefault(it.path) }.map { it.path }

    private val _state = MutableStateFlow(if (binaries.isEmpty()) RootState.NO_SU else failedBefore ?: RootState.OFF)
    val state: StateFlow<RootState> = _state.asStateFlow()

    /** Why it is [RootState.FAILED], for the screen. */
    @Volatile
    var problem: String? = null
        private set

    @Volatile
    private var enabled = false

    /** Grows when the user turns root off: whatever was being tried before that no longer counts. */
    @Volatile
    private var generation = 0

    @Volatile
    private var link: RootLink? = null

    @Volatile
    private var process: Process? = null
    private val connecting = Mutex()
    private var background: Job? = null

    @Volatile
    private var gaveUpAt: Long? = null

    /** «Включить root» is waiting: closing the manager's dialog reopens our screen, which must not start another try. */
    @Volatile
    private var byHand = false

    @Volatile
    private var readyAt = 0L

    @Volatile
    private var quickLosses = 0
    private val log = ShellLog(now)

    override val isAvailable: Boolean get() = _state.value == RootState.READY

    /** The user's choice from the settings, at start and when it changes. */
    @Synchronized
    fun setEnabled(on: Boolean) {
        if (enabled == on) return
        enabled = on
        if (binaries.isEmpty()) {
            if (on) onGaveUp() // the root manager itself is gone, after a firmware update for example
            return
        }
        if (on) {
            gaveUpAt = null
            refresh()
            return
        }
        generation++
        background?.cancel()
        // The wait for an answer cannot be interrupted otherwise.
        if (_state.value == RootState.CONNECTING) process?.destroyForcibly()
        scope.launch {
            connecting.withLock {
                if (enabled) return@withLock
                drop()
                _state.value = RootState.OFF
            }
        }
    }

    /** Connects in the background if it is turned on and not connected. The root manager remembers its answer, so no dialog. */
    @Synchronized
    fun refresh() {
        if (!enabled || binaries.isEmpty() || isAvailable || byHand || background?.isActive == true || !RootRetry.mayStart(gaveUpAt, now())) return
        val mine = generation
        background = scope.launch {
            var failed = 0
            while (enabled && mine == generation && !isAvailable) {
                val next = pause(++failed)
                if (connect(backgroundWaitMs, mine, more = next != null) == RootState.READY) return@launch
                if (next == null) {
                    gaveUpAt = now()
                    if (enabled && mine == generation) onGaveUp()
                    return@launch
                }
                delay(next)
            }
        }
    }

    /** «Включить root»: waits long enough to answer the root manager's dialog. OFF: turned off meanwhile. */
    suspend fun connectByHand(): RootState {
        byHand = true
        try {
            quickLosses = 0
            return connect(byHandWaitMs, generation, more = false).also { if (it != RootState.READY) gaveUpAt = now() }
        } finally {
            byHand = false
        }
    }

    /**
     * Connects if needed and waits for the outcome, not longer than [timeoutMs]. By the try itself, not by [state]:
     * that one still shows how an earlier try ended.
     */
    suspend fun awaitReady(timeoutMs: Long): Boolean {
        refresh()
        val series = synchronized(this) { background?.takeIf { it.isActive } }
        withTimeoutOrNull(timeoutMs) { if (series != null) series.join() else state.first { it != RootState.CONNECTING } }
        return isAvailable
    }

    /** [more]: another try follows, so a failure is not the last word yet and the state stays CONNECTING. */
    private suspend fun connect(waitMs: Long, mine: Int, more: Boolean): RootState = connecting.withLock {
        if (binaries.isEmpty()) return RootState.NO_SU
        if (isAvailable) return RootState.READY
        if (mine != generation) return RootState.OFF
        _state.value = RootState.CONNECTING
        problem = null
        drop() // what a dead helper left behind
        var result = RootState.FAILED
        try {
            result = withContext(Dispatchers.IO) { start(waitMs, mine) }
        } finally {
            if (mine != generation) result = RootState.OFF
            if (result != RootState.READY) drop()
            if (result == RootState.READY) readyAt = now()
            _state.value = if (more && result != RootState.READY && result != RootState.OFF) RootState.CONNECTING else result
        }
        // It may have died between the check and now: nobody would notice, lost() only acts on READY.
        if (result == RootState.READY && link?.isClosed != false) {
            result = RootState.FAILED
            _state.value = if (more) RootState.CONNECTING else result
        }
        L.i("Root", "connect: $result" + (problem?.let { " ($it)" } ?: ""))
        if (result == RootState.READY) {
            gaveUpAt = null
            onReady()
        }
        result
    }

    /** Usually there is one binary. A second one is tried when the first cannot be run or turns us down at once. */
    private suspend fun start(waitMs: Long, mine: Int): RootState {
        for (binary in binaries) {
            val started = now()
            val r = start(binary, waitMs, mine)
            // After a dialog (or none in time) the answer is the user's: do not ask again through another door.
            if (r != RootState.DENIED || mine != generation || now() - started >= QUICK_REFUSAL_MS) return r
        }
        return RootState.DENIED
    }

    private suspend fun start(binary: String, waitMs: Long, mine: Int): RootState {
        val p = try {
            ProcessBuilder(binary, "-c", RootLink.startCommand(apk)).start()
        } catch (e: java.io.IOException) {
            L.w("Root", "cannot run $binary: ${e.message}")
            return RootState.DENIED
        }
        process = p
        if (mine != generation) return RootState.OFF // turned off before [process] was there to be stopped
        val errors = StringBuffer()
        Thread({
            runCatching { p.errorStream.bufferedReader().forEachLine { if (errors.length < 500) errors.append(it).append('\n') } }
        }, "root-errors").apply { isDaemon = true }.start()
        // Reading cannot be interrupted: a helper that says nothing in time is stopped, and the read ends.
        val watchdog = scope.launch(Dispatchers.IO) {
            delay(waitMs)
            L.w("Root", "no answer in $waitMs ms")
            p.destroyForcibly()
        }
        val greeting = try {
            RootLink.greeting(p.inputStream)
        } finally {
            watchdog.cancel()
        }
        when (greeting) {
            RootLink.Greeting.Nothing -> {
                val code = if (p.waitFor(1, TimeUnit.SECONDS)) p.exitValue() else null
                L.w("Root", "$binary refused: exit code $code, ${errors.toString().trim()}")
                return RootState.DENIED
            }
            RootLink.Greeting.SuOnly -> {
                p.waitFor(1, TimeUnit.SECONDS)
                problem = tr("помощник не запустился", "the helper did not start")
                L.w("Root", "helper did not start: ${errors.toString().trim()}")
                return RootState.FAILED
            }
            is RootLink.Greeting.Helper -> {}
        }
        val l = RootLink(p.inputStream, p.outputStream, onClosed = ::lost)
        link = l
        val check = shellResult(l.exec(RootCheck.COMMAND, CHECK_MS)).out
        val problems = RootCheck.problems(check)
        if (problems.isEmpty()) return RootState.READY
        L.w("Root", "check failed: ${check.trim()}")
        problem = tr("не хватает доступа: ${problems.joinToString()}", "missing access: ${problems.joinToString()}")
        return RootState.FAILED
    }

    /** The helper died (killed, or the permission was taken back): try again, Shizuku fills in meanwhile. */
    private fun lost(which: RootLink) {
        if (link !== which) return
        L.w("Root", "helper is gone")
        if (!_state.compareAndSet(RootState.READY, RootState.FAILED) || !enabled) return
        // A helper that keeps dying young is left alone for a while, as after a failed series.
        quickLosses = if (now() - readyAt < 60_000) quickLosses + 1 else 0
        val rest = quickLosses >= 3
        if (rest) gaveUpAt = now()
        val mine = generation
        scope.launch {
            // The series that connected may still be finishing: refresh() would take it for one at work.
            synchronized(this@RootPrivileged) { background }?.join()
            if (rest && enabled && mine == generation) onGaveUp()
            refresh()
        }
    }

    private fun drop() {
        val l = link
        link = null
        // The process first: closing its stdin waits for a write that is stuck there.
        process?.destroy()
        process = null
        l?.close()
    }

    override suspend fun exec(command: String): ShellResult = log.exec(command) { run(command, EXEC_MS) }

    override suspend fun execLong(command: String, timeoutMs: Long): ShellResult = log.execLong(command) { run(command, timeoutMs) }

    private suspend fun run(command: String, timeoutMs: Long): ShellResult {
        val raw = link?.takeIf { isAvailable }?.exec(command, timeoutMs) ?: return ShellResult(-1, tr("Root недоступен", "Root unavailable"))
        return shellResult(raw)
    }

    override suspend fun deleteCache(packageName: String, userId: Int): Boolean =
        (link?.deleteCache(packageName, userId) == true).also { L.d("Shell", "deleteCache $packageName user $userId -> $it") }

    override suspend fun removeTasks(packageNames: Collection<String>, userId: Int): Int =
        if (packageNames.isEmpty()) 0 else link?.removeTasks(packageNames.toList(), userId) ?: 0

    private companion object {
        /** Where root managers put their binary. By full path: nothing in our PATH may stand in for it. */
        val PATHS = listOf("/system/xbin/su", "/system/bin/su", "/sbin/su", "/su/bin/su", "/vendor/bin/su")
        const val EXEC_MS = 60_000L
        const val CHECK_MS = 20_000L
        const val QUICK_REFUSAL_MS = 2_000L
    }
}
