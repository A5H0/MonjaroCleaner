package app.mcleaner.domain

import android.content.SharedPreferences
import app.mcleaner.core.log.L
import app.mcleaner.core.maintenance.CompileFailures
import app.mcleaner.core.maintenance.CompileProgress
import app.mcleaner.core.maintenance.CompileStep
import app.mcleaner.core.maintenance.Dexopt
import app.mcleaner.core.maintenance.RollbackTarget
import app.mcleaner.core.maintenance.RollbackTargets
import app.mcleaner.privileged.Privileged
import app.mcleaner.privileged.shellQuote
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Saved sets of strings: SharedPreferences in the app, a map in tests. */
interface StringSets {
    operator fun get(key: String): Set<String>
    operator fun set(key: String, value: Set<String>)

    companion object {
        fun of(prefs: SharedPreferences) = object : StringSets {
            // A copy: the returned set must not be changed.
            override fun get(key: String): Set<String> = prefs.getStringSet(key, null).orEmpty().toSet()
            override fun set(key: String, value: Set<String>) = prefs.edit().putStringSet(key, value).apply()
        }
    }
}

/**
 * Runs the compile commands, one at a time, and remembers which apps not to compile. The command goes on in the shell
 * even when its caller is cancelled, so an app once started is always waited for and its result is saved.
 */
class AppCompiler(
    private val privileged: Privileged,
    private val sets: StringSets,
    private val updatedAt: (String) -> Long?,
    private val now: () -> Long,
    private val onRefused: suspend (String) -> Unit = {},
    private val firmware: String = "",
) {
    private val _progress = MutableStateFlow<CompileProgress?>(null)
    val progress: StateFlow<CompileProgress?> = _progress.asStateFlow()
    private val mutex = Mutex()

    /** [block] around [run], with the progress shown from start to end. A second session waits for the first. */
    suspend fun <T> session(steps: List<CompileStep>, block: suspend () -> T): T = mutex.withLock {
        _progress.value = CompileProgress(steps)
        try {
            block()
        } finally {
            _progress.value = null
        }
    }

    /** Package → compiled or not; [before]: the states now. Cancel the calling job to stop after the current app. */
    suspend fun run(steps: List<CompileStep>, before: Map<String, String> = emptyMap()): Map<String, Boolean> {
        val done = LinkedHashMap<String, Boolean>()
        for (s in steps) {
            if (!currentCoroutineContext().isActive) L.i("Maintenance", "compile stopped after ${done.size} app(s)")
            currentCoroutineContext().ensureActive()
            _progress.value = CompileProgress(steps, done.toMap(), s.packageName, now())
            withContext(NonCancellable) { done[s.packageName] = compileOne(s, before[s.packageName]) }
        }
        _progress.value = CompileProgress(steps, done.toMap())
        return done
    }

    private suspend fun compileOne(s: CompileStep, before: String?): Boolean {
        // Before the command: without an answer (a timeout, a dead Shizuku) the system may still finish it.
        saveTarget(s.packageName, before)
        val r = privileged.execLong("cmd package compile -m ${s.mode} -f ${shellQuote(s.packageName)}", TIMEOUT_MS)
        val ok = r.ok && "Success" in r.out
        val refused = CompileFailures.isRefusal(r.code, r.out)
        if (!ok) L.w("Maintenance", "compile of ${s.packageName} failed: ${r.code} ${r.out.trim().take(200)}")
        // Only compiled and refused apps: a dead Shizuku or a timeout says nothing about the app.
        if (ok || refused) saveFailures(CompileFailures.update(failures(), mapOf(s.packageName to ok), updatedAt))
        if (refused) onRefused(s.packageName)
        return ok
    }

    /** Apps Android refused to compile on their current install: left out of the plan until they update. */
    fun refused(): Set<String> = CompileFailures.skipped(failures(), updatedAt)

    /** Package → the mode that returns the state before the last compile here; apps updated since are left out. */
    fun rollbackTargets(): Map<String, String> = targets().mapValues { it.value.mode }

    private fun targets() = RollbackTargets.decode(sets[KEY_BEFORE]).filter { (pkg, t) -> install(pkg) == t.install }

    /** Changes when the app or the firmware updates: both reset the compiled code. */
    private fun install(pkg: String): String? = updatedAt(pkg)?.let { "$it-$firmware" }

    private fun saveTarget(pkg: String, before: String?) {
        val install = install(pkg)
        val saved = if (before == null || install == null) targets() - pkg
        else targets() + (pkg to RollbackTarget(RollbackTargets.mode(before), install))
        sets[KEY_BEFORE] = RollbackTargets.encode(saved)
    }

    /** «Попробовать снова». */
    fun forgetRefusal(pkg: String) = saveFailures(failures() - pkg)

    /** Apps the user rolled back: never compiled again, by hand or weekly, until returned to the list. */
    fun rolledBack(): Set<String> = sets[KEY_ROLLED_BACK]

    /** «Вернуть в список». */
    fun forgetRollback(pkg: String) {
        sets[KEY_ROLLED_BACK] = rolledBack() - pkg
        L.i("Maintenance", "rollback of $pkg forgotten")
    }

    /** Package → the mode the user picked instead of the automatic one. */
    fun modes(): Map<String, String> = sets[KEY_MODE].mapNotNull { s ->
        // Only the modes on offer: the value goes into a shell command.
        (s.substringBefore('|') to s.substringAfter('|', "")).takeIf { it.second in MODES }
    }.toMap()

    /** [mode] null: back to the automatic one. */
    fun setMode(pkg: String, mode: String?) {
        val kept = modes() - pkg
        sets[KEY_MODE] = (if (mode == null) kept else kept + (pkg to mode)).mapTo(HashSet()) { (p, m) -> "$p|$m" }
        L.i("Maintenance", "mode of $pkg: ${mode ?: "automatic"}")
    }

    /**
     * Back to [mode], the state before the compile (see [rollbackTargets]). Not `compile --reset`: Android 9 allows it only to
     * root and the system, not to Shizuku.
     */
    suspend fun rollBack(pkg: String, mode: String): Boolean = mutex.withLock {
        withContext(NonCancellable) {
            val r = privileged.execLong("cmd package compile -m $mode -f ${shellQuote(pkg)}", TIMEOUT_MS)
            val ok = r.ok && "Success" in r.out
            if (ok) {
                sets[KEY_ROLLED_BACK] = rolledBack() + pkg
                saveTarget(pkg, null)
            }
            L.i("Maintenance", "rollback of $pkg to $mode: ${if (ok) "done" else "failed ${r.code} ${r.out.trim().take(200)}"}")
            ok
        }
    }

    private fun failures(): Map<String, Long> = CompileFailures.decode(sets[KEY_FAILED])

    private fun saveFailures(f: Map<String, Long>) {
        sets[KEY_FAILED] = CompileFailures.encode(f)
    }

    private companion object {
        const val TIMEOUT_MS = 10 * 60_000L
        const val KEY_FAILED = "compile_failed"
        const val KEY_BEFORE = "compile_before"
        const val KEY_ROLLED_BACK = "compile_rolled_back"
        const val KEY_MODE = "compile_mode"
        val MODES = setOf(Dexopt.PROFILE, Dexopt.FULL)
    }
}
