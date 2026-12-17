package app.mcleaner.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadOnlyShellTest {
    private fun fails(cmd: String) = runCatching { ReadOnlyShell.assertReadOnly(cmd) }.isFailure

    @Test
    fun `finds commands after separators, in substitutions, loops and find -exec`() {
        val names = ReadOnlyShell.commands(
            "echo '== a; rm x'; for d in /a /b; do ls -ld \"\$d\" 2>&1 | head -n 3; done; x=\$(getprop ro.x); " +
                "timeout 5 find /a -type f -exec du -k {} + | sort -rn; echo \"n: \$(wc -l) \$((1 + 2))\"; true",
        ).map { it.first }
        assertEquals(listOf("echo", "for", "ls", "head", "getprop", "find", "du", "sort", "wc", "echo", "true"), names)
    }

    @Test
    fun `catches writes, deletes, su in any position and changing commands`() {
        for (bad in listOf(
            "ls /a; rm -f /a/b; true",
            "ls /a && /system/bin/rm /a/b",
            "echo x > /sdcard/y; true",
            "find /a -name '*.log' -delete",
            "find /a -exec rm {} +",
            "find / -execdir su {} +",
            "ls; su -c id",
            "ls; /system/xbin/su 0 id",
            "ls \$(su -c id)",
            "echo \"\$(su -c id)\"",
            "echo `su -c id`",
            "if su -c id; then true; fi",
            "while su; do true; done",
            "if true; then ls; elif su; then true; fi",
            "env su", "nice su", "command su", "x=1 su",
            "timeout -s KILL 5 su", "timeout 4.5 su", "timeout 10s su",
            "ls\nsu",
            "'su' -c id",
            "\$s -c id",
            "sort -o /sdcard/x a", "uniq a b", "logcat -c", "awk 'BEGIN{system(\"x\")}'",
            "pm clear com.x", "dumpsys activity force-stop com.x", "date -s 20260101",
            "echo \"can't\" > /sdcard/x; echo 'y'",
            "ls >/dev/null2", "ls 2>>/sdcard/x", "ls >| /sdcard/x",
            "echo \$(( \$(su -c id) ))", "echo \$(( `su` ))",
            "sort -ro /sdcard/x a", "sort --output=/sdcard/x a",
            "PATH=/data/local/tmp ls", "LD_PRELOAD=/x.so ls", "IFS=x ls",
            "find / -fprint0 /sdcard/x",
            "echo \${x:-\$(su -c id)}", "p=\${p%/}; \${p}",
            "x=\$((rm -rf /sdcard/x) ); true", "x=\$((echo hi) | sh)", "x=\$((echo hi);(su)); true",
            "true; x=\$((echo \"))\";su) ); true", "true; x=\$((echo '))';su) ); true",
            "for PATH in /data/local/tmp; do ls; done", "read IFS",
        )) assertTrue(bad, fails(bad))
    }

    @Test
    fun `allows quoted arrows, null and stream redirects and plain arithmetic`() {
        ReadOnlyShell.assertReadOnly("echo \"a > b\" 'c > d'; ls >/dev/null 2>&1; ls 2> /dev/null; x=\$((1 + 2)); y=\$(( (t0 + 1) * 2 )); p=\${p%/}; echo \"\${s:-slow}\" \${p}; sort -rn; true")
    }

    @Test
    fun `lets reading commands through, su as a path or a quoted pattern included`() {
        ReadOnlyShell.assertReadOnly(
            "which -a su 2>&1; ls -ldZ /system/xbin/su 2>/dev/null; ps -A | grep -E 'daemonsu| su'; pm list packages; " +
                "if [ \$(date +%s) -ge \$((t0 + 5)) ]; then break; fi; timeout 10 dumpsys dropbox 2>&1 | tail -n 4; true",
        )
    }

    @Test
    fun `finds unquoted variables`() {
        assertEquals(listOf("\$p"), ReadOnlyShell.unquoted("du -k \$p 2>&1; ls \"\$p/x\"; echo \"== \$p\"; echo '\$p'", "p"))
        assertEquals(emptyList<String>(), ReadOnlyShell.unquoted("du -k \"\$p/\"; [ -d \"\$p\" ]; echo \$pk", "p"))
    }
}
