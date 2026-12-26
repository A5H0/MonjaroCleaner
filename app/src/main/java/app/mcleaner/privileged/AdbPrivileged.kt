package app.mcleaner.privileged

import android.os.SystemClock
import app.mcleaner.core.access.AccessState
import app.mcleaner.core.access.AdbCheck
import app.mcleaner.core.access.AdbRetry
import app.mcleaner.core.access.AdbState
import app.mcleaner.core.access.RootCheck
import app.mcleaner.core.access.RootState
import app.mcleaner.core.i18n.tr
import app.mcleaner.core.log.L
import app.mcleaner.core.model.ShellResult
import app.mcleaner.core.policy.RecentTasks
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.InputStream
import java.io.OutputStream

/** How an attempt to start the helper through ADB ended. */
sealed interface AdbOpen {
    /** The helper's stdout and stdin; closing [output] ends the connection. */
    class Opened(val input: InputStream, val output: OutputStream) : AdbOpen
    data object NoNetworkAdb : AdbOpen
    data object NotAuthorized : AdbOpen
    data class Failed(val details: String) : AdbOpen
}

/**
 * Full mode through the head unit's network ADB: one connection with one helper process in it ([RootMain], the same
 * as own root uses), started through `su 0` where the unit has it and with plain ADB rights otherwise.
 * A command cut off by a lost connection fails and is never repeated: it may have been carried out.
 */
class AdbPrivileged(
    private val scope: CoroutineScope,
    /** Whether adbd has accepted MCleaner's key before. Until then only the user's opening of the app asks for it. */
    private val known: () -> Boolean,
    private val setKnown: (Boolean) -> Unit,
    private val byHandWaitMs: Int = AdbAutostart.AUTH_WAIT_MS,
    private val backgroundWaitMs: Int = AdbAutostart.BACKGROUND_AUTH_WAIT_MS,
    private val greetingMs: Long = 20_000,
    private val now: () -> Long = SystemClock::elapsedRealtime,
    private val pause: (Int) -> Long? = AdbRetry::pauseMs,
    private val sdk: Int = android.os.Build.VERSION.SDK_INT,
    /** Connects and starts the helper; the argument is how long to wait for «Разрешить отладку», ms. */
    private val open: suspend (Int) -> AdbOpen,
) : Privileged {
    private val _state = MutableStateFlow(if (known()) AdbState.CONNECTING else AdbState.NOT_AUTHORIZED)
    val state: StateFlow<AdbState> = _state.asStateFlow()

    /** Why it is [AdbState.FAILED], for the screen. */
    @Volatile
    var problem: String? = null
        private set

    /** «Подключить» is at work. */
    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    @Volatile
    private var link: RootLink? = null
    private val connecting = Mutex()
    private var background: Job? = null

    /** Something asked for the connection while the background series was resting. */
    private val poke = Channel<Unit>(Channel.CONFLATED)

    @Volatile
    private var readyAt = 0L

    @Volatile
    private var quickLosses = 0
    private val log = ShellLog(now)

    override val isAvailable: Boolean get() = _state.value.ready

    /** Connects in the background if not connected, with retries. Never brings up the first «Разрешить отладку». */
    @Synchronized
    fun refresh() {
        if (isAvailable || _busy.value || !known()) return
        if (background?.isActive == true) {
            poke.trySend(Unit)
            return
        }
        background = scope.launch {
            var failed = 0
            var unanswered = 0
            while (!isAvailable) {
                val r = connect(backgroundWaitMs)
                if (r.ready) return@launch
                unanswered = if (r == AdbState.NOT_AUTHORIZED) unanswered + 1 else 0
                if (unanswered >= AdbRetry.UNANSWERED) {
                    // The permission was taken back: do not bring the question up over and over.
                    setKnown(false)
                    return@launch
                }
                val rest = pause(++failed) ?: return@launch
                withTimeoutOrNull(rest) { poke.receive() }
            }
        }
    }

    /** The app is opened: the first connection ever is asked for here, the later ones come by themselves. */
    fun onAppOpened() {
        if (known()) refresh() else connectByHand()
    }

    /** «Подключить»: waits long enough to answer «Разрешить отладку». */
    fun connectByHand() {
        if (!_busy.compareAndSet(expect = false, update = true)) return
        scope.launch {
            val r = try {
                quickLosses = 0
                connect(byHandWaitMs, byHand = true)
            } finally {
                _busy.value = false
            }
            if (!r.ready) refresh()
        }
    }

    /** «Проверить снова» while connected: whether the helper still answers. A dead one is noticed and replaced by [lost]. */
    suspend fun check(): Boolean = exec("id -u").ok

    /** Connects if needed and waits for it, not longer than [timeoutMs]. */
    suspend fun awaitReady(timeoutMs: Long): Boolean {
        refresh()
        withTimeoutOrNull(timeoutMs) { _state.first { it.ready } }
        return isAvailable
    }

    private suspend fun connect(waitMs: Int, byHand: Boolean = false): AdbState = connecting.withLock {
        if (isAvailable) return _state.value
        // A background retry does not flicker between «не подключено» and «подключаюсь».
        if (byHand) _state.value = if (known()) AdbState.CONNECTING else AdbState.NOT_AUTHORIZED
        problem = null
        drop()
        var result = AdbState.FAILED
        try {
            result = withContext(Dispatchers.IO) { start(waitMs) }
        } finally {
            if (!result.ready) drop()
            if (result.ready) readyAt = now()
            _state.value = result
        }
        // It may have died between the check and now: nobody would notice, lost() only acts on a ready state.
        if (result.ready && link?.isClosed != false) {
            result = AdbState.FAILED
            _state.value = result
        }
        L.i("Adb", "connect: $result" + (problem?.let { " ($it)" } ?: ""))
        if (result.ready) setKnown(true)
        result
    }

    private suspend fun start(waitMs: Int): AdbState {
        val s = when (val o = open(waitMs)) {
            AdbOpen.NoNetworkAdb -> return AdbState.OFF
            AdbOpen.NotAuthorized -> return AdbState.NOT_AUTHORIZED
            is AdbOpen.Failed -> {
                problem = o.details.ifBlank { null }
                return AdbState.FAILED
            }
            is AdbOpen.Opened -> o
        }
        // Reading cannot be interrupted: a helper that says nothing in time loses its connection, and the read ends.
        val watchdog = scope.launch(Dispatchers.IO) {
            delay(greetingMs)
            L.w("Adb", "no helper in $greetingMs ms")
            runCatching { s.output.close() }
        }
        val greeting = try {
            RootLink.greeting(s.input)
        } finally {
            watchdog.cancel()
        }
        if (greeting !is RootLink.Greeting.Helper) {
            runCatching { s.output.close() }
            problem = tr("помощник не запустился", "the helper did not start")
            return AdbState.FAILED
        }
        val l = RootLink(s.input, s.output, onClosed = ::lost)
        link = l
        val check = shellResult(l.exec(RootCheck.COMMAND, CHECK_MS)).out
        val problems = AdbCheck.problems(check)
        if (problems.isNotEmpty()) {
            L.w("Adb", "check failed: ${check.trim()}")
            problem = tr("не хватает доступа: ${problems.joinToString()}", "missing access: ${problems.joinToString()}")
            return AdbState.FAILED
        }
        return if (greeting.uid == 0) AdbState.ROOT else AdbState.SHELL
    }

    /** ADB was turned off or adbd restarted. */
    private fun lost(which: RootLink) {
        if (link !== which) return
        val was = _state.value
        if (!was.ready || !_state.compareAndSet(was, AdbState.CONNECTING)) return
        L.w("Adb", "connection is gone")
        // One that keeps dying young is left alone until something asks for it again.
        quickLosses = if (now() - readyAt < 60_000) quickLosses + 1 else 0
        if (quickLosses >= 3) {
            _state.value = AdbState.FAILED
            return
        }
        scope.launch {
            // The series that connected may still be finishing: refresh() would take it for one at work.
            synchronized(this@AdbPrivileged) { background }?.join()
            refresh()
        }
    }

    private fun drop() {
        val l = link
        link = null
        l?.close()
    }

    override suspend fun exec(command: String): ShellResult = log.exec(command) { run(command, EXEC_MS) }

    override suspend fun execLong(command: String, timeoutMs: Long): ShellResult = log.execLong(command) { run(command, timeoutMs) }

    private suspend fun run(command: String, timeoutMs: Long): ShellResult {
        val raw = link?.takeIf { isAvailable }?.exec(command, timeoutMs) ?: return ShellResult(-1, tr("ADB недоступен", "ADB unavailable"))
        return shellResult(raw)
    }

    override suspend fun deleteCache(packageName: String, userId: Int): Boolean =
        (link?.deleteCache(packageName, userId) == true).also { L.d("Shell", "deleteCache $packageName user $userId -> $it") }

    override suspend fun removeTasks(packageNames: Collection<String>, userId: Int): Int {
        if (packageNames.isEmpty()) return 0
        val removed = link?.removeTasks(packageNames.toList(), userId) ?: return 0
        // Android 9 with ADB rights only: no REMOVE_TASKS (0 comes back), but stacks may be removed. As ShizukuPrivileged does.
        if (removed != 0 || sdk > 28 || _state.value != AdbState.SHELL) return removed
        val stopped = packageNames.toSet()
        RecentTasks.orphansToRestore(RecentTasks.parseRecents(exec("dumpsys activity recents").out), stopped)
            .forEach { exec("am stack move-task $it ${RecentTasks.NO_SUCH_STACK} true >/dev/null 2>&1; true") }
        return RecentTasks.stacksToRemove(RecentTasks.parseStacks(exec("am stack list").out), stopped).count { exec("am stack remove $it").ok }
    }

    companion object {
        private const val EXEC_MS = 60_000L
        private const val CHECK_MS = 20_000L

        /** What the ADB shell runs: the helper as root if `su 0` works there, as shell if not. */
        fun startCommand(apk: String): String {
            val start = RootLink.startCommand(apk)
            return "if [ \"\$(su 0 id -u </dev/null 2>/dev/null)\" = 0 ]; then exec su 0 sh -c ${shellQuote(start)}; else $start; fi"
        }
    }
}

/** The full mode as the rest of MCleaner sees it. Own root and Shizuku ([FullAccess]) are kept in the code but not used. */
class AdbAccess(val adb: AdbPrivileged, scope: CoroutineScope) : Privileged by adb {
    val state: StateFlow<AccessState> = adb.state.map(::of).stateIn(scope, SharingStarted.Eagerly, of(adb.state.value))

    fun refresh() = adb.refresh()

    private fun of(s: AdbState) = AccessState(RootState.NO_SU, ShizukuState.NOT_INSTALLED, s)
}
