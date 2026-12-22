package app.mcleaner.core.junk

/**
 * Where the head unit keeps its own logs, from the ECARX adapt API (`com.ecarx.xui.adaptapi.device.log.DeviceLog`):
 * logcat, events and `top` snapshots in /data/log, kernel and DLT logs, network captures, ANR, dropbox, recovery.
 * For `log-folders.txt` in the journal export: owner, rights and size, so we can see what shell may read or clear.
 */
object SystemLogFolders {
    val FOLDERS = listOf(
        "/data/log", "/data/kernellog", "/mnt/userdata/DLT", "/data/tcpdump", "/data/anr", "/data/tombstones",
        "/data/misc/bluetooth/logs", "/data/system/dropbox", "/cache/recovery",
    )

    val COMMAND: String =
        "for d in ${FOLDERS.joinToString(" ")} ; do echo \"== \$d\"; ls -ld \$d 2>&1; du -sk \$d 2>&1 | tail -n 3; done; " +
            "echo '== /data/log contents'; ls -la /data/log 2>&1 | head -n 60; " +
            // 310 MB on the Monjaro, writer unknown: a running tcpdump and its parent, or the init rc that starts one.
            "echo '== /data/tcpdump contents'; ls -la /data/tcpdump 2>&1 | head -n 40; " +
            "echo '== tcpdump processes'; for p in \$(pidof tcpdump); do echo \"--- \$p: \$(tr '\\0' ' ' < /proc/\$p/cmdline 2>/dev/null)\"; " +
            "pp=\$(cut -d' ' -f4 /proc/\$p/stat 2>/dev/null); echo \"    parent \$pp: \$(tr '\\0' ' ' < /proc/\$pp/cmdline 2>/dev/null)\"; done; " +
            "echo '== tcpdump in init rc'; grep -rn tcpdump /system/etc/init /vendor/etc/init /odm/etc/init 2>/dev/null | head -n 20; true"

    /**
     * Who writes the head unit's logs, for `log-writers.txt`: SELinux mode (what shell may change), the logger
     * services and log properties, the init rc files that define a logcat service (which property starts it,
     * where and how much it writes), and every running logcat with its command line and parent. On the
     * Monjaro the 1 GB in /data/log comes from the `logcat_sdcard` service.
     */
    val WRITERS_COMMAND: String =
        "echo '== getenforce'; getenforce 2>&1; " +
            "echo '== services'; getprop | grep -E 'init.svc.*log' 2>&1; " +
            "echo '== log properties'; getprop | grep -i -E 'log' | head -n 80; " +
            "echo '== init rc'; for f in \$(grep -rl -E 'logcat_sdcard|service .*logcat' /system/etc/init /vendor/etc/init /odm/etc/init 2>/dev/null | head -n 8); do " +
            "echo \"--- \$f\"; grep -n -B3 -A14 -E 'logcat' \"\$f\" | head -n 80; done; " +
            "echo '== logcat processes'; for p in \$(pidof logcat); do " +
            "echo \"--- \$p [\$(stat -c %U /proc/\$p 2>/dev/null)]: \$(tr '\\0' ' ' < /proc/\$p/cmdline 2>/dev/null)\"; " +
            "pp=\$(cut -d' ' -f4 /proc/\$p/stat 2>/dev/null); " +
            "echo \"    parent \$pp: \$(tr '\\0' ' ' < /proc/\$pp/cmdline 2>/dev/null)\"; done 2>&1 | head -n 60; " +
            "echo '== /data/log newest'; ls -lt /data/log 2>&1 | head -n 4; true"
}
