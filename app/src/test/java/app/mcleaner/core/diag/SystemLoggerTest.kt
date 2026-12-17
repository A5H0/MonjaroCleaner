package app.mcleaner.core.diag

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SystemLoggerTest {
    private val carOut = """
        selinux=Permissive
        service=running
        enable=1
        kb=1015572
        files=102
        newest=log_logcat@19700101_00-00-04-651-PC_4894.log
        bytes=9032060
    """.trimIndent()

    @Test
    fun `status of the car logger is read`() {
        assertEquals(
            LoggerStatus("Permissive", "running", "1", 1015572, 102, "log_logcat@19700101_00-00-04-651-PC_4894.log", 9032060),
            SystemLogger.parseStatus(carOut),
        )
    }

    @Test
    fun `a missing service and folder read as unknown`() {
        val s = SystemLogger.parseStatus("selinux=Enforcing\nservice=\nenable=\nkb=\nfiles=0\nnewest=\nbytes=\n")
        assertEquals(LoggerStatus("Enforcing", null, null, null, 0, null, null), s)
        assertFalse(s.serviceExists)
    }

    @Test
    fun `write rate comes from the growth of the newest file`() {
        val a = SystemLogger.parseStatus(carOut)
        val b = a.copy(newestBytes = a.newestBytes!! + 1_536_000)
        assertEquals(150.0, SystemLogger.writeRateKbPerSec(a, b, seconds = 10.0)!!, 0.01)
    }

    @Test
    fun `no write rate across a rotation or a different file`() {
        val a = SystemLogger.parseStatus(carOut)
        assertNull(SystemLogger.writeRateKbPerSec(a, a.copy(newestBytes = 1000), seconds = 10.0))
        assertNull(SystemLogger.writeRateKbPerSec(a, a.copy(newestFile = "other.log"), seconds = 10.0))
        assertNull(SystemLogger.writeRateKbPerSec(a, a.copy(newestBytes = null), seconds = 10.0))
    }

    @Test
    fun `stop test tells whether the service stopped and came back`() {
        val ok = SystemLogger.parseStopTest("after_stop=stopped\nafter_start=running\n")
        assertTrue(ok.canStop)
        assertTrue(ok.restored)
        val refused = SystemLogger.parseStopTest("after_stop=running\nafter_start=running\n")
        assertFalse(refused.canStop)
        val notBack = SystemLogger.parseStopTest("after_stop=stopped\nafter_start=stopped\n")
        assertTrue(notBack.canStop)
        assertFalse(notBack.restored)
    }

    @Test
    fun `top writers are counted by tag with warnings and errors from threadtime and brief lines`() {
        val tail = """
            ial line cut by tail -c
            12-17 18:22:01.123  1451  1451 I CarService: speed 0
            12-17 18:22:01.124  1451  1460 I CarService: speed 1
            12-17 18:22:01.200   900   901 E Some Tag  : boom
            12-17 18:22:01.300  2000  2001 D CarService: debug
            W/WifiHAL (  612): scan
            12-17 18:22:02.000 E/TimeFormat( 1451): time format
            2026-12-17 18:22:02.100  1000  1451  1460 I YearUid: threadtime with year and uid
            garbage without a tag
        """.trimIndent()
        val top = SystemLogger.topWriters(tail, limit = 10)
        assertEquals(listOf(Writer("CarService", 3, 0), Writer("Some Tag", 1, 1), Writer("TimeFormat", 1, 1), Writer("WifiHAL", 1, 1), Writer("YearUid", 1, 0)), top)
        assertEquals(7, SystemLogger.parsedLines(tail))
    }

    @Test
    fun `tail commands read only the newest file and stay under the shell output cap`() {
        assertTrue(SystemLogger.TAIL_FOR_COUNT_COMMAND.contains("tail -c ${SystemLogger.TAIL_BYTES}"))
        assertTrue(SystemLogger.TAIL_BYTES < 200_000)
        // Only the logger's own pieces: another newer file or folder in /data/log must not be read instead.
        for (cmd in listOf(SystemLogger.TAIL_LINES_COMMAND, SystemLogger.TAIL_FOR_COUNT_COMMAND, SystemLogger.STATUS_COMMAND)) {
            assertTrue(cmd, cmd.contains("ls -td ${SystemLogger.FOLDER}/log_logcat*"))
        }
        assertTrue(SystemLogger.TAIL_LINES_COMMAND.endsWith("; true"))
    }

    @Test
    fun `switch commands stop or start the service and report its state`() {
        assertTrue(SystemLogger.switchCommand(on = false).startsWith("setprop ctl.stop ${SystemLogger.SERVICE};"))
        assertTrue(SystemLogger.switchCommand(on = true).startsWith("setprop ctl.start ${SystemLogger.SERVICE};"))
        assertTrue(SystemLogger.switchCommand(on = false).endsWith("; true"))
        assertEquals("stopped", SystemLogger.parseState("state=stopped\n"))
        assertNull(SystemLogger.parseState("state=\n"))
    }

    @Test
    fun `status reports how much the old numbered pieces take`() {
        assertEquals(1012440L, SystemLogger.parseStatus(carOut + "\noldkb=1012440").oldPiecesKb)
        assertNull(SystemLogger.parseStatus(carOut).oldPiecesKb)
        assertTrue(SystemLogger.STATUS_COMMAND.contains("du -ck ${SystemLogger.OLD_PIECES}"))
    }

    @Test
    fun `cleaning removes only the numbered old pieces of the logger`() {
        assertEquals("/data/log/log_logcat@*.log.[0-9]*", SystemLogger.OLD_PIECES)
        val cmd = SystemLogger.CLEAN_COMMAND
        assertTrue(cmd, cmd.contains("rm -f ${SystemLogger.OLD_PIECES};"))
        assertEquals("one rm, nothing else is deleted", 1, Regex("""\brm\b""").findAll(cmd).count())
        assertFalse("never recursive", cmd.contains("rm -r"))
        assertTrue(cmd.endsWith("; true"))
        // Sizes of the pieces themselves, before and after: the logger's own writes do not skew the result.
        assertTrue(cmd, cmd.startsWith("echo \"before=\$(du -ck ${SystemLogger.OLD_PIECES}"))
        assertTrue(cmd, cmd.contains("echo \"after=\$(du -ck ${SystemLogger.OLD_PIECES}"))
    }

    @Test
    fun `clean output gives freed and left sizes and the rm errors`() {
        assertEquals(CleanResult(0, 1012440, 0, emptyList()), SystemLogger.parseClean(0, "before=1012440\nafter=0\n"))
        assertEquals(
            CleanResult(0, 1000, 2000, listOf("rm: /data/log/log_logcat@a.log.007: Is a directory")),
            SystemLogger.parseClean(0, "before=3000\nrm: /data/log/log_logcat@a.log.007: Is a directory\nafter=2000\n"),
        )
        assertEquals(CleanResult(0, null, null, emptyList()), SystemLogger.parseClean(0, "before=\nafter=\n"))
        assertEquals(124, SystemLogger.parseClean(124, "before=1024440").code)
    }

    @Test
    fun `the glob matches only the numbered pieces of the real car folder`() {
        val glob = java.nio.file.FileSystems.getDefault().getPathMatcher("glob:" + SystemLogger.OLD_PIECES.substringAfterLast('/'))
        fun matches(name: String) = glob.matches(java.nio.file.Paths.get(name))
        for (name in listOf("log_logcat@19700101_00-00-04-737-PC_4897.log.001", "log_logcat@19700101_00-00-05-059-PC_4896.log.099")) {
            assertTrue(name, matches(name))
        }
        for (name in listOf(
            "log_logcat@19700101_00-00-04-737-PC_4897.log", // the current file
            "log_top@19700101_00-00-04-737-PC_4897.log",
            "log_top@19700101_00-00-04-737-PC_4897.log.001",
            "log_logcat_x.log.001",
            "log_logcat@a.log.",
            "events.log.001",
        )) {
            assertFalse(name, matches(name))
        }
    }

    @Test
    fun `commands always end successfully and restart what they stop`() {
        assertTrue(SystemLogger.STATUS_COMMAND.endsWith("; true"))
        val t = SystemLogger.STOP_TEST_COMMAND
        assertTrue(t, t.indexOf("ctl.stop ${SystemLogger.SERVICE}") < t.indexOf("ctl.start ${SystemLogger.SERVICE}"))
        assertTrue(t.endsWith("; true"))
    }
}
