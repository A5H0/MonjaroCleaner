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
}
