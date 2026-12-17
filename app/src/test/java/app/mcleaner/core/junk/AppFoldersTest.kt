package app.mcleaner.core.junk

import app.mcleaner.core.ReadOnlyShell
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppFoldersTest {
    private val cmd = AppFolders.COMMAND

    @Test
    fun `sizes every package folder on its own, so a slow one shows up as slow instead of vanishing`() {
        assertTrue(cmd, cmd.contains("for p in /sdcard/Android/data/*/ /sdcard/Android/media/*/ /sdcard/Android/obb/*/ ; do"))
        assertTrue(cmd, cmd.contains("timeout 3 du -sk \"\$p\""))
        assertTrue("a package du could not finish is marked", cmd.contains("\"\${s:-slow}\""))
        assertTrue("packages past the budget are marked, not dropped", cmd.contains("printf 'late"))
        // Slow packages are the big ones: detailed first.
        val slow = cmd.indexOf("grep '^slow'")
        val sized = cmd.indexOf("grep '^[0-9]'")
        assertTrue(cmd, slow in 0 until sized)
    }

    @Test
    fun `details the biggest packages, two levels and the largest files`() {
        assertTrue(cmd, cmd.contains("head -n ${AppFolders.DETAILED} | while read -r kb p; do"))
        assertTrue(cmd, cmd.contains("du -k -d 2 \"\$p/\""))
        // One streaming walk that timeout stops cleanly, sorted first: the filter runs on 200 lines with builtins only.
        assertTrue(cmd, cmd.contains("timeout 4 du -a -k \"\$p/\" 2>/dev/null | sort -rn | head -n 2000 | while read -r fk f"))
        assertTrue("only files, no program per line", cmd.contains("[ -f \"\$f\" ] && echo \"\$fk\t\$f\"; done | head -n 10"))
    }

    @Test
    fun `sizes each top folder of sdcard on its own, Android excepted, after the package data`() {
        val top = cmd.indexOf("top=\$(for d in /sdcard/* /sdcard/.[!.]* ; do")
        assertTrue(cmd, top > cmd.indexOf("Android/data/*/"))
        assertTrue(cmd, top > cmd.indexOf("du -a -k"))
        assertTrue("already sized per package", cmd.contains("[ \"\$d\" = /sdcard/Android ] && continue"))
        assertTrue(cmd, cmd.contains("timeout 2 du -sk \"\$d\""))
        // The folders too big to size in time are the interesting ones: listed first, not sorted to the bottom.
        val slow = cmd.indexOf("printf '%s\\n' \"\$top\" | grep '^slow'")
        assertTrue(cmd, slow > top && slow < cmd.indexOf("printf '%s\\n' \"\$top\" | grep '^[0-9]' | sort -rn"))
        assertTrue(cmd, cmd.contains("ls -la /sdcard/"))
    }

    @Test
    fun `stays under the shell limits of 200 000 chars and 60 s`() {
        val cap = Regex("""\| head -c (\d+); true$""").find(cmd)?.groupValues?.get(1)?.toInt()
        assertTrue("the whole output is capped: $cmd", cap != null && cap <= 190_000)
        assertTrue("each walk is time-limited", Regex("""timeout \d+ du""").findAll(cmd).count() >= 4)
        assertTrue(cmd, Regex("""timeout \d+ ls -la /sdcard/""").containsMatchIn(cmd))
        val deadlines = Regex("""\[ \$\(cut -d\. -f1 /proc/uptime\) -ge \$\(\(t0 \+ (\d+)\)\) \]""").findAll(cmd).map { it.groupValues[1].toInt() }.toList()
        assertEquals("package sizing, the detail loop and the top folders stop at deadlines", 3, deadlines.size)
        assertTrue("about 47 s at worst: $deadlines", deadlines.last() <= 42)
        assertTrue("uptime, not a clock the unit may set mid-export", cmd.startsWith("{ t0=\$(cut -d. -f1 /proc/uptime); "))
        assertFalse(cmd, cmd.contains("date"))
    }

    @Test
    fun `only reads and quotes the paths`() {
        ReadOnlyShell.assertReadOnly(cmd)
        for (v in listOf("p", "f")) assertEquals(v, emptyList<String>(), ReadOnlyShell.unquoted(cmd, v))
        assertTrue(cmd, cmd.endsWith("; true"))
    }
}
