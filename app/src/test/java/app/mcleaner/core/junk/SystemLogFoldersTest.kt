package app.mcleaner.core.junk

import org.junit.Assert.assertTrue
import org.junit.Test

class SystemLogFoldersTest {
    @Test
    fun `command sizes every ECARX log folder and lists data log`() {
        val cmd = SystemLogFolders.COMMAND
        for (d in listOf("/data/log", "/data/kernellog", "/mnt/userdata/DLT", "/data/tcpdump", "/data/anr", "/data/tombstones", "/data/system/dropbox", "/cache/recovery")) {
            assertTrue(d, cmd.contains("$d "))
        }
        assertTrue(cmd, cmd.contains("ls -la /data/log 2>&1 | head -n"))
        assertTrue("a missing folder must not fail the snapshot", cmd.endsWith("; true"))
    }

    @Test
    fun `writers command shows SELinux, the logger service, its rc file and every logcat with its parent`() {
        val cmd = SystemLogFolders.WRITERS_COMMAND
        assertTrue(cmd, cmd.contains("getenforce"))
        assertTrue(cmd, cmd.contains("init.svc"))
        assertTrue(cmd, cmd.contains("logcat_sdcard"))
        assertTrue(cmd, cmd.contains("/vendor/etc/init"))
        assertTrue(cmd, cmd.contains("pidof logcat"))
        assertTrue(cmd, cmd.contains("/proc/\$p/cmdline"))
        assertTrue("output stays bounded", cmd.contains("head -n"))
        assertTrue(cmd, cmd.endsWith("; true"))
    }

    @Test
    fun `the snapshot shows the network captures and who writes them`() {
        val cmd = SystemLogFolders.COMMAND
        assertTrue(cmd, cmd.contains("ls -la /data/tcpdump 2>&1 | head -n"))
        assertTrue(cmd, cmd.contains("pidof tcpdump"))
        assertTrue(cmd, cmd.contains("/vendor/etc/init"))
    }
}
