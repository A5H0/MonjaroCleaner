package app.mcleaner.core.diag

/**
 * Why Android itself started anew without a restart of the unit. When a system thread hangs for a minute, the watchdog
 * kills the system process. Its record in the dropbox names the thread; on the car it is soon pushed out by thousands
 * of strictmode records, so also the stacks of the system process from /data/anr (readable with root only).
 */
object SystemRestarts {
    const val COMMAND =
        "echo '== uptime, boot id'; cat /proc/uptime /proc/sys/kernel/random/boot_id; " +
            "for t in system_server_watchdog system_server_crash SYSTEM_RESTART; do echo \"== \$t\"; " +
            "dumpsys dropbox --print \$t 2>&1 | grep -vE '^  (\\||native:)' | head -c 30000; done; " +
            "echo '== stacks'; for f in \$(ls -t /data/anr 2>/dev/null | head -n 20); do " +
            // The watchdog dumps the system process first; an app's ANR starts with the app.
            "if grep -m 1 '^Cmd line: ' /data/anr/\$f 2>/dev/null | grep -q system_server; then " +
            "echo \"== \$f\"; grep -vE '^  (\\||native:)' /data/anr/\$f | head -c 45000; fi; done | head -c 90000; true"
}
