package app.mcleaner.core.autostart

import app.mcleaner.core.policy.BoostPolicy

/** An app's BOOT_COMPLETED receiver. [library]: added by a library (WorkManager, Firebase), not the app's own. */
data class BootReceiver(val className: String, val enabled: Boolean, val library: Boolean) {
    companion object {
        private val LIBRARY_PREFIXES = listOf("androidx.work.", "com.google.firebase.", "com.google.android.gms.", "androidx.profileinstaller.")

        fun isLibrary(className: String): Boolean = LIBRARY_PREFIXES.any(className::startsWith)
    }
}

enum class AutostartState {
    /** Will get the boot signal and start with the unit. */
    WILL_START,

    /** Force-stopped (by «Ускорить», «Закрыть», MCleaner's autostart switch or the firmware): no start signals until opened. */
    STOPPED,
    FROZEN,

    /** All its boot receivers are disabled (only the firmware or root can do that). */
    RECEIVER_OFF,
}

data class AutostartApp(
    val packageName: String,
    val label: String,
    val isSystem: Boolean,
    /** ApplicationInfo.FLAG_STOPPED. */
    val stopped: Boolean,
    val frozen: Boolean,
    val receivers: List<BootReceiver>,
) {
    val state: AutostartState
        get() = when {
            frozen -> AutostartState.FROZEN
            stopped -> AutostartState.STOPPED
            receivers.none { it.enabled } -> AutostartState.RECEIVER_OFF
            else -> AutostartState.WILL_START
        }

    /** Starts at boot only to reschedule background jobs (WorkManager and the like). */
    val onlyLibrary: Boolean get() = receivers.isNotEmpty() && receivers.all { it.library }
}

object AutostartPolicy {
    /**
     * Turning autostart off keeps the app force-stopped. System and car apps, MCleaner itself and Shizuku are left
     * alone: stopping them breaks the car or MCleaner.
     */
    fun canToggle(app: AutostartApp, selfPackage: String): Boolean {
        val pkg = app.packageName
        return !app.isSystem && pkg != selfPackage && !BoostPolicy.isAccessApp(pkg) && !BoostPolicy.isCarSystem(pkg)
    }

    /**
     * Checked again when MCleaner actually stops an app (the list may come from an imported or shared-storage
     * backup): [protected] = accessibility services, notification listeners, launchers, keyboard. Android 9
     * turns off an accessibility service for good when its app is force-stopped.
     */
    fun mayKeepStopped(app: AutostartApp, selfPackage: String, protected: Set<String>): Boolean =
        canToggle(app, selfPackage) && app.packageName !in protected
}

/** How a process got started in this boot. */
data class ProcStart(val type: String, val component: String)

sealed interface StartReason {
    /** By a broadcast: its own autostart (boot, Bluetooth, time, widget…). */
    data object Self : StartReason

    /** Its screen was opened by another app ([by] = package, null if the log no longer says who). */
    data class OpenedBy(val by: String?) : StartReason

    /** Opened from the home screen. */
    data object User : StartReason

    /** Started for a service or a provider another app called. */
    data object Service : StartReason
    data object NotStarted : StartReason

    /** The log no longer reaches back to the boot. */
    data object Unknown : StartReason
}

/**
 * Reads the system log of this boot (the in-memory log starts empty at every boot, so no time filter is needed —
 * which matters on head units whose clock jumps). `am_proc_start` in the events buffer says why each process
 * started; `ActivityManager: START … from uid N` says who opened a screen.
 */
object AutostartLog {
    /**
     * «START u0 …» lines come from system_server; logd filters by pid itself. Reading and grepping the whole
     * system,main log took 45–60 s on the head unit and starved `dumpsys meminfo` of CPU.
     */
    const val ACTIVITY_STARTS_COMMAND =
        "p=\$(pidof system_server) && logcat -d -b system,main --pid=\$p 2>/dev/null | grep 'ActivityManager: START u' | tail -c 190000"

    // Every brace and bracket escaped: Android's regex engine (ICU) rejects a bare «}» or «]» the JVM accepts.
    private val procStart = Regex("""am_proc_start: \[\d+,\d+,\d+,([^,]+),([^,]*),([^\]]*)\]""")
    private val activityStart = Regex("""ActivityManager: START u\d+ \{.*?cmp=([^/\s\}]+)/[^\}]*\} from uid (\d+)""")

    fun firstStarts(events: String): Map<String, ProcStart> {
        val result = LinkedHashMap<String, ProcStart>()
        for (line in events.lineSequence()) {
            val m = procStart.find(line) ?: continue
            val pkg = m.groupValues[1].substringBefore(':')
            if (pkg !in result) result[pkg] = ProcStart(m.groupValues[2], m.groupValues[3])
        }
        return result
    }

    /** The events buffer still holds this boot's start: boot_progress markers are written in the first seconds. */
    fun coversBoot(events: String): Boolean = events.contains("boot_progress_start")

    fun activityCallers(system: String): Map<String, Int> {
        val result = LinkedHashMap<String, Int>()
        for (line in system.lineSequence()) {
            val m = activityStart.find(line) ?: continue
            result.putIfAbsent(m.groupValues[1], m.groupValues[2].toInt())
        }
        return result
    }

    /** [nameOf]: uid → package; [homePackages]: launchers, whose starts count as «opened by hand». */
    fun reason(
        pkg: String,
        starts: Map<String, ProcStart>,
        callers: Map<String, Int>,
        nameOf: (Int) -> String?,
        homePackages: Set<String>,
        coversBoot: Boolean,
    ): StartReason {
        val start = starts[pkg] ?: return if (coversBoot) StartReason.NotStarted else StartReason.Unknown
        return when (start.type) {
            "broadcast" -> StartReason.Self
            "activity" -> {
                val by = callers[pkg]?.let(nameOf)
                when {
                    by == null -> StartReason.OpenedBy(null)
                    by == pkg -> StartReason.Self
                    by in homePackages -> StartReason.User
                    else -> StartReason.OpenedBy(by)
                }
            }
            else -> StartReason.Service
        }
    }
}
