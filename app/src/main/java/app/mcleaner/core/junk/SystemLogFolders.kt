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
            "echo '== /data/log contents'; ls -la /data/log 2>&1 | head -n 60; true"
}
