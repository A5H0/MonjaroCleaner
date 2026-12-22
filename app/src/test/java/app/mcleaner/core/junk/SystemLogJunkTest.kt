package app.mcleaner.core.junk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Names from the Monjaro's log-folders.txt and root.txt, 2026-12-22. */
class SystemLogJunkTest {
    private val now = 1_797_946_800_000L // 2026-12-22 16:40 +03
    private val hour = 3600L
    private val s = now / 1000

    @Test
    fun `old pieces of the firmware's logs are listed with their size`() {
        val out = """
            |1200.50 4000.00
            |$s 10240 81ff /data/log/log_logcat@19700101_00-00-04-636-PC_4968.log
            |$s 10240 81ff /data/log/log_top@19700101_00-00-04-700-PC_4968.log
            |${s - 25 * hour} 10485868 81ff /data/log/log_logcat@19700101_00-00-02-785-PC_4929.log.001
            |${s - 30 * hour} 1672174 81ff /data/log/log_top@19700101_00-00-04-714-PC_4937.log
            |${s - 48 * hour} 413731 81a0 /data/tombstones/tombstone_00
            |${s - 48 * hour} 425074 8180 /data/anr/anr_2026-12-21-20-36-30-245
            |${s - 48 * hour} 5000 81a4 /data/tcpdump/capture_01.pcap
        """.trimMargin()
        assertEquals(
            listOf(
                JunkItem("/data/log/log_logcat@19700101_00-00-02-785-PC_4929.log.001", 10485868, JunkCategory.SYSTEM_LOGS),
                JunkItem("/data/log/log_top@19700101_00-00-04-714-PC_4937.log", 1672174, JunkCategory.SYSTEM_LOGS),
                JunkItem("/data/tombstones/tombstone_00", 413731, JunkCategory.SYSTEM_LOGS),
                JunkItem("/data/anr/anr_2026-12-21-20-36-30-245", 425074, JunkCategory.SYSTEM_LOGS),
                JunkItem("/data/tcpdump/capture_01.pcap", 5000, JunkCategory.NET_CAPTURES),
            ),
            SystemLogJunk.parse(out, now),
        )
    }

    @Test
    fun `the last day, files from before the clock was set, folders and links stay`() {
        val p = "/data/log/log_logcat@19700101_00-00-04-714-PC_4937.log"
        listOf(
            "${s - 23 * hour} 100 81ff $p", // the last day: a fault just now can still be looked into
            "${s + 9 * hour} 100 81ff $p", // the clock jumped back
            "4 100 81ff $p", // written before GPS set the clock: may be the current one
            "${s - 48 * hour} 100 41ff $p", // a folder
            "${s - 48 * hour} 100 a1ff $p", // a link
            "garbage",
            "",
        ).forEach { assertEquals(it, emptyList<JunkItem>(), SystemLogJunk.parse("1200.50 4000.00\n$it", now)) }
        // The unit's own clock is not set yet: nothing is old.
        assertEquals(emptyList<JunkItem>(), SystemLogJunk.parse("60.00 100.00\n${s - 48 * hour} 100 81ff $p", nowMs = 60_000))
    }

    @Test
    fun `only the known file names of the known folders`() {
        listOf(
            "/data/log/config.xml", "/data/log/log_logcat@1/../../../system/packages.xml", "/data/log/sub/log_logcat@1.log", "/data/system/dropbox/a.txt",
            "/data/tombstones/keep", "/data/anr/../x", "/data/tcpdump/settings.conf", "/data/data/com.x/a.log", "/data/log/log_logcat@a b.log", "/sdcard/x.log",
        ).forEach { assertNull(it, SystemLogJunk.categoryOf(it)) }
    }

    @Test
    fun `a unit that only slept keeps everything written since its last boot`() {
        val up = 72 * hour
        val out = """
            |$up.10 100.00
            |${s - 30 * hour} 10 81ff /data/log/log_logcat@19700101_00-00-04-636-PC_4968.log.001
            |${s - 30 * hour} 10 81a0 /data/tombstones/tombstone_03
            |${s - 71 * hour} 10 8180 /data/anr/anr_1
            |${s - 90 * hour} 10 81a0 /data/tombstones/tombstone_04
        """.trimMargin()
        assertEquals(listOf("/data/tombstones/tombstone_04"), SystemLogJunk.parse(out, now)!!.map { it.path })
    }

    @Test
    fun `pieces of the newest boot stay even when their dates look old`() {
        // The clock started at a wrong date after 2020: this boot's first pieces look days old.
        val old = s - 48 * hour
        val out = """
            |600.00 100.00
            |$old 10 81ff /data/log/log_logcat@19700101_00-00-04-636-PC_4968.log.001
            |$old 10 81ff /data/log/log_top@19700101_00-00-04-700-PC_4968.log
            |$old 10 81ff /data/log/log_logcat@19700101_00-00-04-636-PC_999.log
            |$s 10 81ff /data/log/log_logcat@boot_without_number.log
            |$old 10 81ff /data/log/log_logcat@boot_without_number.log.002
        """.trimMargin()
        assertEquals(listOf("/data/log/log_logcat@19700101_00-00-04-636-PC_999.log"), SystemLogJunk.parse(out, now)!!.map { it.path })
    }

    @Test
    fun `without the uptime nothing can be judged`() {
        assertNull(SystemLogJunk.parse("", now))
        assertNull(SystemLogJunk.parse("${s - 48 * hour} 10 81a0 /data/tombstones/tombstone_03", now))
    }
}
