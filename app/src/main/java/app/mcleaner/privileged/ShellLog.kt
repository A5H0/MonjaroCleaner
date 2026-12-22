package app.mcleaner.privileged

import android.os.SystemClock
import app.mcleaner.core.log.ExecThrottle
import app.mcleaner.core.log.L
import app.mcleaner.core.model.ShellResult

/** Journal lines about commands, the same for root and Shizuku. */
internal class ShellLog(private val now: () -> Long = SystemClock::elapsedRealtime) {
    private val throttle = ExecThrottle()

    suspend fun exec(command: String, run: suspend () -> ShellResult): ShellResult {
        val t0 = now()
        val r = run()
        val ms = now() - t0
        val d = throttle.decide(command, r.ok, t0)
        if (d.log) {
            val head = "exec `${command.take(300)}` -> ${r.code} in $ms ms, ${r.out.length} chars" + if (d.skipped > 0) " (+${d.skipped} same runs not logged)" else ""
            val out = r.out.trim().take(600)
            if (r.ok) L.d("Shell", head) else L.w("Shell", if (out.isEmpty()) head else "$head\n$out")
        }
        return r
    }

    suspend fun execLong(command: String, run: suspend () -> ShellResult): ShellResult {
        val t0 = now()
        val r = run()
        val line = "exec long `${command.take(300)}` -> ${r.code} in ${now() - t0} ms"
        if (r.ok) L.i("Shell", line) else L.w("Shell", line + "\n" + r.out.take(600))
        return r
    }
}

/** "<exitCode>\n<output>" of [ShellUserService] and the root helper. */
internal fun shellResult(raw: String?): ShellResult =
    if (raw == null) ShellResult(-1, "") else ShellResult(raw.substringBefore('\n').trim().toIntOrNull() ?: -1, raw.substringAfter('\n', ""))
