package app.mcleaner.core.diag

/**
 * Is root usable on the head unit? For `root.txt` in the journal export. The Monjaro's journal showed a root
 * process `daemonsu:0`, the daemon of SuperSU-style root, but nothing says MCleaner may use it.
 *
 * This only looks; it never runs `su`. With SuperSU every `su` call is a request to `daemonsu`, which checks its
 * policy for the calling uid; with no saved decision for shell (uid 2000, which is what Shizuku runs as) it opens
 * SuperSU's grant dialog on the screen («Superuser request: ADB shell»), defaulting to deny after a countdown.
 * Magisk behaves the same for shell. A `su -c id` in the export could therefore pop a dialog on the car screen
 * while driving, or record a «deny» that blocks later requests. Even `su -v` (handled by SuperSU's client itself)
 * is left out: other `su` builds parse arguments differently. So the binaries are read as files (`grep -a` for
 * the vendor's strings), not run.
 *
 * Also: what shell may already list and read in /data/anr, /data/tombstones and /data/system/dropbox. The car's
 * SELinux is permissive, but owner and mode still apply; `dumpsys dropbox` lists the drop box without root.
 */
object RootProbe {
    /** Where root tools put `su`, its daemon and helpers; only existing ones (or unreadable parents) are printed. */
    val PATHS = listOf(
        "/system/xbin/su", "/system/bin/su", "/sbin/su", "/su/bin/su", "/su/xbin/su", "/system/sbin/su", "/vendor/bin/su",
        "/system/bin/.ext/.su", "/system/xbin/daemonsu", "/system/xbin/sugote", "/system/xbin/supolicy",
        "/system/etc/install-recovery.sh", "/system/bin/install-recovery.sh", "/system/etc/.installed_su_daemon",
        "/system/app/SuperSU", "/system/app/Superuser.apk", "/sbin/magisk",
        "/data/adb", "/data/adb/su", "/data/adb/magisk", "/data/adb/ksu", "/data/adb/ap", "/su",
    )

    /** Binaries whose strings tell SuperSU, Magisk, KingRoot or an AOSP debug `su` apart. */
    val BINARIES = listOf("/system/xbin/su", "/system/bin/su", "/sbin/su", "/su/bin/su", "/system/xbin/daemonsu")

    val PROPS = listOf(
        "ro.debuggable", "ro.secure", "ro.build.type", "ro.build.tags", "ro.adb.secure", "service.adb.root",
        "ro.boot.verifiedbootstate", "ro.boot.veritymode", "ro.boot.selinux", "persist.sys.root_access",
    )

    val PROTECTED = listOf("/data/anr", "/data/tombstones", "/data/system/dropbox")

    /** Root manager apps by package name (Magisk may hide under a random one). */
    const val MANAGERS = "supersu|chainfire|magisk|superuser|kinguser|kingroot|kingo|koushikdutta|noshufou|kernelsu|weishu|apatch"

    val COMMAND: String =
        "{ echo '== id'; id 2>&1; echo '== SELinux'; getenforce 2>&1; " +
            "echo '== properties'; for p in ${PROPS.joinToString(" ")} ; do echo \"\$p=[\$(getprop \$p)]\"; done; " +
            "echo '== su binaries'; echo \"PATH=\$PATH\"; which -a su daemonsu magisk 2>&1; " +
            "for f in ${PATHS.joinToString(" ")} ; do ls -ldZ \"\$f\" 2>&1 | grep -v 'No such file'; done; " +
            "echo '== who made them (strings read from the files, nothing is run)'; " +
            "for f in ${BINARIES.joinToString(" ")} ; do [ -f \"\$f\" ] && echo \"\$f: \$(grep -a -o -i -E " +
            "'supersu|chainfire|magisk|topjohnwu|kinguser|kingroot|koush|kernelsu' \"\$f\" 2>/dev/null | sort | uniq -c | head -n 6 | tr '\\n' ' ')\"; done; " +
            "echo '== root processes'; ps -A -o USER,PID,PPID,LABEL,ARGS 2>&1 | grep -iE 'daemonsu|magisk|ksud|(^|[ /])su( |\$)' | grep -v grep | head -n 20; " +
            "echo '== mounts'; grep -E ' /su | /sbin |magisk|supersu' /proc/mounts 2>&1 | head -n 10; " +
            "echo '== root manager apps'; timeout 10 pm list packages 2>&1 | grep -iE '$MANAGERS' | head -n 20; " +
            "echo '== protected log folders, as shell'; for d in ${PROTECTED.joinToString(" ")} ; do echo \"-- \$d\"; ls -ldZ \"\$d\" 2>&1; " +
            "kb=\$(timeout 5 du -sk \"\$d\" 2>/dev/null | cut -f1); echo \"listed by shell: \$(ls \"\$d\" 2>/dev/null | wc -l) entries, \${kb:-?} KB counted\"; " +
            "ls -la \"\$d\" 2>&1 | head -n 12; f=\$(ls -t \"\$d\" 2>/dev/null | head -n 1); " +
            "[ -n \"\$f\" ] && { timeout 2 head -c 1 \"\$d/\$f\" >/dev/null 2>&1 && echo \"newest readable: \$f\" || echo \"newest not readable: \$f\"; }; done; " +
            "for i in 0 1 2 3 4 5 6 7 8 9; do ls -l /data/tombstones/tombstone_0\$i 2>/dev/null; done; " +
            "echo '== dumpsys dropbox, newest entries (readable without root)'; timeout 10 dumpsys dropbox 2>&1 | tail -n 40; " +
            "} 2>&1 | head -c 60000; true"
}
