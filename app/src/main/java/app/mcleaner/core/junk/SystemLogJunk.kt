package app.mcleaner.core.junk

/**
 * The head unit's old logs in /data, for «Найти мусор» and the automatic cleanup: the firmware's logcat and top
 * pieces in /data/log (484 MB on the Monjaro), ANR traces, tombstones; apart from them, network captures in
 * /data/tcpdump. Shizuku runs as root there, so nothing goes by folder: only files with these exact names,
 * regular ones, untouched for [MIN_AGE_S] and older than the last boot. /data/system/dropbox is left alone: Android keeps an index of it in
 * memory and limits its size itself.
 */
object SystemLogJunk {
    /** The last day stays, so a fault just now can still be looked into. */
    const val MIN_AGE_S = 24 * 3600L

    /** The clock may have been corrected by a little since the boot. */
    private const val BOOT_MARGIN_S = 10 * 60L

    /** The boot number in the firmware's log names; the logger's own files of one start share all before `.log`. */
    private val bootNumber = Regex("""-PC_(\d+)\.log""")

    private val systemLogs = listOf(
        Regex("""^/data/log/log_(logcat|top)@[A-Za-z0-9_@.-]+$"""),
        Regex("""^/data/anr/(anr_|trace_|traces)[A-Za-z0-9_.-]*$"""),
        Regex("""^/data/tombstones/tombstone_\d+$"""),
    )
    private val captures = Regex("""^/data/tcpdump/[A-Za-z0-9_@.:-]+\.(pcap|pcapng|cap)\d*(\.\d+)?$""")

    /**
     * The uptime (sleep included), then `<mtime, s> <bytes> <raw mode, hex> <path>`; stat does not follow links,
     * so a link shows as one.
     */
    const val LIST_COMMAND = "cat /proc/uptime; stat -c '%Y %s %f %n' /data/log/log_logcat@* /data/log/log_top@* /data/anr/* " +
        "/data/tombstones/tombstone_* /data/tcpdump/* 2>/dev/null; true"

    fun categoryOf(path: String): JunkCategory? = when {
        systemLogs.any { it.matches(path) } -> JunkCategory.SYSTEM_LOGS
        captures.matches(path) -> JunkCategory.NET_CAPTURES
        else -> null
    }

    /**
     * What may go: nothing written since the last boot (the unit may only sleep for days), nor any piece of the
     * newest boot's logs, whatever their dates say. Null without the uptime: nothing can be judged then.
     */
    fun parse(out: String, nowMs: Long): List<JunkItem>? {
        val lines = out.lines()
        val uptimeS = lines.first().trim().split(' ').takeIf { it.size == 2 }?.first()?.toDoubleOrNull()?.toLong() ?: return null
        val nowS = nowMs / 1000
        val cutoff = minOf(nowS - MIN_AGE_S, nowS - uptimeS - BOOT_MARGIN_S)
        val files = lines.drop(1).mapNotNull(::entry)
        val logs = files.filter { it.path.startsWith("/data/log/") }
        val newestBoot = logs.mapNotNull { boot(it.path) }.maxOrNull()
        val newestFiles = logs.groupBy { it.path.substringBefore('@') }.values.mapTo(HashSet()) { kind -> base(kind.maxBy { it.mtimeS }.path) }
        return files.filter { f ->
            // Dated before 2020: written before GPS set the unit's clock, the age is unknown.
            f.regular && f.mtimeS in AutoCleanSchedule.CLOCK_SET_MS / 1000..cutoff &&
                !(f.path.startsWith("/data/log/") && (base(f.path) in newestFiles || (newestBoot != null && boot(f.path) == newestBoot)))
        }.map { JunkItem(it.path, it.size, it.category) }
    }

    private class Entry(val mtimeS: Long, val size: Long, val regular: Boolean, val path: String, val category: JunkCategory)

    private fun entry(line: String): Entry? {
        val f = line.trim().split(' ', limit = 4)
        if (f.size < 4) return null
        return Entry(
            mtimeS = f[0].toLongOrNull() ?: return null,
            size = f[1].toLongOrNull() ?: return null,
            regular = (f[2].toIntOrNull(16) ?: return null) and TYPE_MASK == REGULAR,
            path = f[3],
            category = categoryOf(f[3]) ?: return null,
        )
    }

    private fun base(path: String) = path.substringBefore(".log")

    private fun boot(path: String): Long? = bootNumber.find(path)?.groupValues?.get(1)?.toLongOrNull()

    private const val TYPE_MASK = 0xF000
    private const val REGULAR = 0x8000
}
