package app.mcleaner.core.diag

/** The head unit's own log writer, as `key=value` lines of [SystemLogger.STATUS_COMMAND]; null = not reported. */
data class LoggerStatus(
    val selinux: String?,
    val service: String?,
    val enabledProp: String?,
    val folderKb: Long?,
    val files: Int?,
    val newestFile: String?,
    val newestBytes: Long?,
    /** The rotated pieces (.log.001…) that «Удалить старые файлы журнала» would remove. */
    val oldPiecesKb: Long? = null,
) {
    val serviceExists: Boolean get() = service != null
}

/** The logger service as MCleaner sees it. [CHANGING]: stopping or starting; [UNKNOWN]: the command failed. */
enum class ServiceState { RUNNING, STOPPED, CHANGING, MISSING, UNKNOWN }

/**
 * «Удалить старые файлы журнала»: shell [code] (0 = ran), KB [freedKb] and [leftKb] of old pieces (null = size
 * unknown), and rm's [errors] for the files it could not remove.
 */
data class CleanResult(val code: Int, val freedKb: Long?, val leftKb: Long?, val errors: List<String>)

/** One log tag in the tail of /data/log: [lines] it wrote, [problems] of them warnings or errors. */
data class Writer(val tag: String, val lines: Int, val problems: Int)

/** [canStop]: the service stopped on request; [restored]: it runs again after the test. */
data class StopTest(val afterStop: String?, val afterStart: String?) {
    val canStop: Boolean get() = afterStop == "stopped"
    val restored: Boolean get() = afterStart == "running"
}

/**
 * The Monjaro firmware runs the `logcat_sdcard` init service (switched on by `persist.service.logcat.enable`):
 * it writes the whole system log into /data/log in 10 MB pieces, keeping about 1 GB, ~150 KB/s while the unit
 * runs. The firmware's SELinux is permissive, so shell may be able to stop it. This only looks and tests:
 * the stop test starts the service again right away.
 */
object SystemLogger {
    const val SERVICE = "logcat_sdcard"
    const val FOLDER = "/data/log"

    /** Only the logger's own pieces (log_logcat@….log, .log.001…): another newer file or folder is not read. */
    private const val PIECES = "$FOLDER/log_logcat*"

    val STATUS_COMMAND: String =
        "echo \"selinux=\$(getenforce 2>&1)\"; echo \"service=\$(getprop init.svc.$SERVICE)\"; " +
            "echo \"enable=\$(getprop persist.service.logcat.enable)\"; " +
            "echo \"kb=\$(du -sk $FOLDER 2>/dev/null | cut -f1)\"; echo \"files=\$(ls $FOLDER 2>/dev/null | wc -l)\"; " +
            "n=\$(ls -td $PIECES 2>/dev/null | head -n 1); echo \"newest=\$n\"; " +
            "echo \"bytes=\$([ -n \"\$n\" ] && stat -c %s \"\$n\" 2>/dev/null)\"; " +
            "echo \"oldkb=\$(du -ck $OLD_PIECES 2>/dev/null | tail -n 1 | cut -f1)\"; true"

    /**
     * The logger's rotated pieces: «log_logcat@….log.001» and on. The current «….log» it writes into, log_top
     * and anything else in /data/log stay. The folder is rwxrwxrwx, so shell may remove files in it.
     */
    const val OLD_PIECES = "$FOLDER/log_logcat@*.log.[0-9]*"

    /**
     * Removes [OLD_PIECES] (no match: the glob stays literal and rm -f is silent). The pieces' own size before and
     * after, so the logger's writes meanwhile do not skew it; rm's errors come out in between (stderr is merged).
     */
    val CLEAN_COMMAND: String =
        "echo \"before=\$(du -ck $OLD_PIECES 2>/dev/null | tail -n 1 | cut -f1)\"; rm -f $OLD_PIECES; " +
            "echo \"after=\$(du -ck $OLD_PIECES 2>/dev/null | tail -n 1 | cut -f1)\"; true"

    fun parseClean(code: Int, out: String): CleanResult {
        val v = values(out)
        val before = v.text("before")?.toLongOrNull()
        val after = v.text("after")?.toLongOrNull()
        val freed = if (before != null && after != null) (before - after).coerceAtLeast(0) else null
        val errors = out.lineSequence().map { it.trim() }.filter { it.startsWith("rm:") }.toList()
        return CleanResult(code, freed, after, errors)
    }

    /** Stops the service, reads its state, starts it again and reads it once more: about 4 s without logging. */
    val STOP_TEST_COMMAND: String =
        "setprop ctl.stop $SERVICE; sleep 2; echo \"after_stop=\$(getprop init.svc.$SERVICE)\"; " +
            "setprop ctl.start $SERVICE; sleep 2; echo \"after_start=\$(getprop init.svc.$SERVICE)\"; true"

    /** The switch in «Логи системы»: off stops the service until the unit restarts, on starts it again. */
    fun switchCommand(on: Boolean): String =
        "setprop ${if (on) "ctl.start" else "ctl.stop"} $SERVICE; sleep 2; echo \"state=\$(getprop init.svc.$SERVICE)\"; true"

    fun parseState(out: String): String? = values(out).text("state")

    fun stateOf(service: String?): ServiceState = when (service) {
        null -> ServiceState.MISSING
        "running" -> ServiceState.RUNNING
        "stopped" -> ServiceState.STOPPED
        else -> ServiceState.CHANGING
    }

    /** If the test left it stopped. */
    val START_COMMAND: String = "setprop ctl.start $SERVICE; sleep 2; echo \"after_start=\$(getprop init.svc.$SERVICE)\"; true"

    /** Under the 200 000-character shell output cap. */
    const val TAIL_BYTES = 150_000

    private const val NEWEST = "n=\$(ls -td $PIECES 2>/dev/null | head -n 1); [ -n \"\$n\" ] && "

    /** The end of the newest log piece, for [topWriters]: about 1 000 lines, the last seconds of logging. */
    val TAIL_FOR_COUNT_COMMAND: String = NEWEST + "tail -c $TAIL_BYTES \"\$n\"; true"

    /** The last lines as they are, for `data-log-tail.txt` in the journal export. */
    val TAIL_LINES_COMMAND: String = "echo \"== \$(ls -td $PIECES 2>/dev/null | head -n 1)\"; " + NEWEST + "tail -n 300 \"\$n\" | cut -c1-400; true"

    // threadtime «12-17 18:22:01.123  1451  1460 I Tag: text» (optionally with a year and a uid column),
    // time «12-17 18:22:01.123 I/Tag( 1451): text», brief «W/Tag (  612): text».
    private const val STAMP = """^(?:\d\d\d\d-)?\d\d-\d\d \d\d:\d\d:\d\d\.\d+"""
    private val threadtime = Regex(STAMP + """(?:\s+\w+)?\s+\d+\s+\d+\s+([VDIWEF])\s+(.*?)\s*: """)
    private val time = Regex(STAMP + """\s+([VDIWEF])/(.*?)\s*\(\s*\d+\): """)
    private val brief = Regex("""^([VDIWEF])/(.*?)\s*\(\s*\d+\): """)

    private fun tagged(tail: String): List<Pair<Char, String>> = tail.lineSequence().mapNotNull { line ->
        (threadtime.find(line) ?: time.find(line) ?: brief.find(line))?.let { m -> m.groupValues[1][0] to m.groupValues[2] }
    }.filter { it.second.isNotEmpty() }.toList()

    fun parsedLines(tail: String): Int = tagged(tail).size

    /** The tags that wrote most in [tail], busiest first. */
    fun topWriters(tail: String, limit: Int = 15): List<Writer> =
        tagged(tail).groupBy { it.second }
            .map { (tag, rows) -> Writer(tag, rows.size, rows.count { it.first in "WEF" }) }
            .sortedWith(compareByDescending<Writer> { it.lines }.thenBy { it.tag })
            .take(limit)

    private fun values(out: String): Map<String, String> = out.lineSequence().mapNotNull { line ->
        val i = line.indexOf('=')
        if (i <= 0) null else line.substring(0, i).trim() to line.substring(i + 1).trim()
    }.toMap()

    private fun Map<String, String>.text(key: String): String? = this[key]?.takeIf { it.isNotEmpty() }

    fun parseStatus(out: String): LoggerStatus {
        val v = values(out)
        return LoggerStatus(
            selinux = v.text("selinux"),
            service = v.text("service"),
            enabledProp = v.text("enable"),
            folderKb = v.text("kb")?.toLongOrNull(),
            files = v.text("files")?.toIntOrNull(),
            newestFile = v.text("newest"),
            newestBytes = v.text("bytes")?.toLongOrNull(),
            oldPiecesKb = v.text("oldkb")?.toLongOrNull(),
        )
    }

    /** KB/s from two readings [seconds] apart; null when the file rotated or another file became the newest. */
    fun writeRateKbPerSec(first: LoggerStatus, second: LoggerStatus, seconds: Double): Double? {
        val a = first.newestBytes ?: return null
        val b = second.newestBytes ?: return null
        if (first.newestFile == null || first.newestFile != second.newestFile || b < a || seconds <= 0) return null
        return (b - a) / 1024.0 / seconds
    }

    fun parseStopTest(out: String): StopTest {
        val v = values(out)
        return StopTest(v.text("after_stop"), v.text("after_start"))
    }
}
