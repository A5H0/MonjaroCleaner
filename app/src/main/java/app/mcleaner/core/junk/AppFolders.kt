package app.mcleaner.core.junk

/**
 * What apps leave in their public folders on shared storage, for `app-files.txt` in the journal export: the data
 * for app-specific junk rules (thumbnails, downloaded updates, logs inside `Android/data/<pkg>/files`), written
 * only for what is really found on the car. Only reads.
 */
object AppFolders {
    val BASES = listOf("/sdcard/Android/data", "/sdcard/Android/media", "/sdcard/Android/obb")

    /** Packages shown in detail, biggest first; every package still gets its total. */
    const val DETAILED = 25

    /**
     * 1. Every package folder in [BASES], sized one by one (`du -sk`, 3 s each) so that a package too big to size
     *    in time shows up as `slow` instead of vanishing (a single `du -d 1` would drop the folder it was still
     *    walking, most likely the biggest). Past 18 s the rest are listed as `late`.
     * 2. For the [DETAILED] biggest, `slow` ones first: first- and second-level folders, and the 10 largest files
     *    (from one streaming `du -a`, which `timeout` stops cleanly, sorted before the file filter so that the
     *    filter, builtins only, sees 2000 lines: enough past the folders, which outweigh their files; `find -exec du {} +` would lose its batch). Stops at 26 s.
     * 3. The top of /sdcard: each folder but Android sized on its own (2 s each, until 42 s; `slow` first), and every entry,
     *    hidden ones included (ad SDK folders, `LOST.DIR`, `.Trash*`).
     *
     * Bounded for the shell service (60 s, 200 000 chars, the whole output is rejected above that): every walk has
     * its own `timeout`, worst case about 47 s on a cold car eMMC; the output is cut at 180 000 chars. Deadlines
     * count from /proc/uptime: the unit may set its clock from GPS or the network during the export. Toybox
     * `timeout` exits 142 on Android 9 (124 elsewhere), so nothing here relies on its exit code.
     */
    val COMMAND: String =
        "{ t0=\$(cut -d. -f1 /proc/uptime); " +
            "echo '== package folders in Android/data, media, obb, KB (slow: not sized in 3 s, late: not sized, time budget spent)'; " +
            "pk=\$(for p in ${BASES.joinToString(" ") { "$it/*/" }} ; do [ -d \"\$p\" ] || continue; p=\${p%/}; " +
            "if ${after(18)}; then printf 'late\\t%s\\n' \"\$p\"; continue; fi; " +
            "s=\$(timeout 3 du -sk \"\$p\" 2>/dev/null | cut -f1); printf '%s\\t%s\\n' \"\${s:-slow}\" \"\$p\"; done); " +
            "list=\$({ printf '%s\\n' \"\$pk\" | grep '^slow'; printf '%s\\n' \"\$pk\" | grep '^[0-9]' | sort -rn; }); " +
            "printf '%s\\n' \"\$list\" | head -n 150; printf '%s\\n' \"\$pk\" | grep '^late' | head -n 50; " +
            "echo \"(package folders: \$(printf '%s\\n' \"\$pk\" | grep -c /))\"; " +
            "printf '%s\\n' \"\$list\" | head -n $DETAILED | while read -r kb p; do [ -d \"\$p\" ] || continue; " +
            "if ${after(26)}; then echo '(time budget spent, the rest is skipped)'; break; fi; " +
            "echo \"== \$p (\$kb)\"; timeout 4 du -k -d 2 \"\$p/\" 2>/dev/null | sort -rn | head -n 20; " +
            "echo '-- largest files, KB'; timeout 4 du -a -k \"\$p/\" 2>/dev/null | sort -rn | head -n 2000 | " +
            "while read -r fk f; do [ -f \"\$f\" ] && echo \"\$fk\t\$f\"; done | head -n 10; done; " +
            "echo '== /sdcard folders, KB (Android: see above; slow: not sized in 2 s, late: time budget spent)'; " +
            "top=\$(for d in /sdcard/* /sdcard/.[!.]* ; do [ \"\$d\" = /sdcard/Android ] && continue; [ -d \"\$d\" ] || continue; " +
            "if ${after(42)}; then echo \"late\t\$d\"; continue; fi; " +
            "s=\$(timeout 2 du -sk \"\$d\" 2>/dev/null | cut -f1); echo \"\${s:-slow}\t\$d\"; done); " +
            "{ printf '%s\\n' \"\$top\" | grep '^slow'; printf '%s\\n' \"\$top\" | grep '^[0-9]' | sort -rn; " +
            "printf '%s\\n' \"\$top\" | grep '^late'; } | head -n 80; " +
            "echo '== /sdcard entries'; timeout 3 ls -la /sdcard/ 2>&1 | head -n 80; " +
            "} 2>&1 | head -c 180000; true"

    /** True once [seconds] have passed since `t0`, by uptime. */
    private fun after(seconds: Int) = "[ \$(cut -d. -f1 /proc/uptime) -ge \$((t0 + $seconds)) ]"
}
