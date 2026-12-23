package app.mcleaner.domain

import app.mcleaner.core.i18n.tr
import app.mcleaner.core.log.L
import app.mcleaner.core.maintenance.LaunchTime
import app.mcleaner.privileged.Privileged
import app.mcleaner.privileged.shellQuote
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

sealed interface LaunchResult {
    data class Measured(val ms: Int) : LaunchResult
    data class Skipped(val reason: String) : LaunchResult
}

/**
 * «Замерить запуск»: opens an app that is not running with `am start -W` and reads how long it took. One warm-up
 * start (so files are read from memory both before and after compiling), then [RUNS] measured ones, the median kept.
 * After each start MCleaner's task comes back to the front (the same screen, not a second copy) and the app is
 * closed with `am kill` — never force-stop, which would also cancel its alarms and jobs. An app that keeps running
 * after that is not measured.
 */
class LaunchMeter(private val privileged: Privileged, private val bringBack: suspend () -> Unit) {

    /** Any process of the app — `pkg`, `pkg:push`, `pkg:service` — means it is running. Without a shell: «running». */
    suspend fun isRunning(pkg: String): Boolean =
        privileged.exec("ps -A -o NAME | grep -E ${shellQuote(processPattern(pkg))}").out.isNotBlank()

    suspend fun measure(pkg: String, component: String): LaunchResult {
        if (isRunning(pkg)) return LaunchResult.Skipped(tr("работает сейчас — закройте его, чтобы замерить", "running now — close it to measure"))
        val times = mutableListOf<Int>()
        try {
            for (i in 0..RUNS) {
                currentCoroutineContext().ensureActive()
                val out = privileged.execLong("am start -W $LAUNCHER_INTENT -n ${shellQuote(component)}", START_TIMEOUT_MS).out
                val t = LaunchTime.parse(out)
                if (!close(pkg)) return LaunchResult.Skipped(tr("не закрывается после запуска — замер невозможен", "keeps running after start — cannot be measured"))
                if (t == null) {
                    L.w("Maintenance", "launch of $pkg not measured: ${out.trim().take(300)}")
                    return LaunchResult.Skipped(tr("не открылось", "did not open"))
                }
                if (i > 0) times += t
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            withContext(NonCancellable) { close(pkg) }
            throw e
        }
        val ms = LaunchTime.median(times) ?: return LaunchResult.Skipped(tr("не открылось", "did not open"))
        L.i("Maintenance", "launch of $pkg: $times ms, median $ms")
        return LaunchResult.Measured(ms)
    }

    /** MCleaner's own task to the front, so the app goes to the background where `am kill` can close it. */
    private suspend fun close(pkg: String): Boolean {
        bringBack()
        delay(SETTLE_MS)
        // `am kill` closes only background apps: right after the switch the app may still count as on screen,
        // so it is sent again until the app is gone.
        repeat(KILL_TRIES) {
            privileged.exec("am kill ${shellQuote(pkg)}")
            delay(400)
            if (!isRunning(pkg)) return true
        }
        return false
    }

    companion object {
        const val RUNS = 3

        /** `pkg` or `pkg:<name>`, dots taken literally. */
        fun processPattern(pkg: String): String = "^" + pkg.replace(".", "\\.") + "(:.*)?$"

        private const val START_TIMEOUT_MS = 30_000L
        private const val SETTLE_MS = 800L

        /**
         * On a busy unit Android counts the app as «in the background» only 10 s after the switch (its own timer for
         * a screen that has not settled), and `am kill` does nothing until then. 30 tries of 400 ms wait longer than that.
         */
        private const val KILL_TRIES = 30

        /** As the launcher starts apps: an existing task comes to the front instead of a second copy. */
        private const val LAUNCHER_INTENT = "-a android.intent.action.MAIN -c android.intent.category.LAUNCHER -f 0x10200000"
    }
}
