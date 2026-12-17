package app.mcleaner.core.diag

import app.mcleaner.core.ReadOnlyShell
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RootProbeTest {
    private val cmd = RootProbe.COMMAND

    @Test
    fun `looks for su binaries, daemonsu, root manager apps, root properties and SELinux`() {
        for (s in listOf(
            "/system/xbin/su ", "/system/bin/su ", "/sbin/su ", "/su/bin/su ", "/data/adb/magisk ", "which -a su",
            "ps -A", "daemonsu", "pm list packages", "chainfire", "magisk", "getenforce",
            "ro.debuggable", "ro.secure", "ro.build.type", "service.adb.root",
        )) assertTrue(s, cmd.contains(s))
        assertTrue(cmd, cmd.contains("ls -ldZ \"\$f\""))
    }

    @Test
    fun `checks what shell can already list and read in the protected log folders`() {
        for (d in listOf("/data/anr", "/data/tombstones", "/data/system/dropbox")) assertTrue(d, cmd.contains("$d "))
        assertTrue(cmd, cmd.contains("ls -ldZ \"\$d\""))
        assertTrue(cmd, cmd.contains("ls -la \"\$d\" 2>&1 | head -n"))
        assertTrue(cmd, cmd.contains("timeout 10 dumpsys dropbox 2>&1 | tail -n"))
        assertTrue("an unknown size shows as ?", cmd.contains("\${kb:-?} KB counted"))
        assertTrue("a FIFO cannot block the read", cmd.contains("timeout 2 head -c 1 \"\$d/\$f\""))
    }

    @Test
    fun `never runs su, so no grant dialog can appear on the car screen`() {
        assertFalse(ReadOnlyShell.commands(cmd).any { it.first in setOf("su", "daemonsu", "magisk", "sh") })
        ReadOnlyShell.assertReadOnly(cmd)
        // Outside quoted patterns, a bare `su` is only an argument of `which` or the end of a path.
        val code = cmd.replace(Regex("""'[^']*'"""), "''")
        val bare = Regex("""(?<![\w./-])su(?![\w.-])""").findAll(code).map { code.substring(maxOf(0, it.range.first - 9), it.range.first) }.toList()
        assertEquals(listOf("which -a "), bare)
    }

    @Test
    fun `is bounded and quoted`() {
        val cap = Regex("""\| head -c (\d+); true$""").find(cmd)?.groupValues?.get(1)?.toInt()
        assertTrue("the whole output is capped: $cmd", cap != null && cap <= 100_000)
        for (v in listOf("f", "d")) assertEquals(v, emptyList<String>(), ReadOnlyShell.unquoted(cmd, v))
    }
}
