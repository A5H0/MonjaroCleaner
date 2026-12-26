package app.mcleaner.data

import android.content.Context
import android.provider.Settings
import app.mcleaner.core.log.L

/** Which boot MCleaner last started in on its own, and through which signal. */
class StartupStore(private val context: Context) {
    private val prefs = context.getSharedPreferences("startup", Context.MODE_PRIVATE)

    /** Settings.Global.BOOT_COUNT: grows by one with every boot of the unit, and when Android alone starts anew; null if the firmware hides it. */
    fun bootCount(): Int? = app.mcleaner.core.policy.StartupGate.bootKey(
        runCatching { Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1) }.getOrDefault(-1).takeIf { it >= 0 },
        kernelBootId(),
    )

    private fun kernelBootId(): String? = runCatching { java.io.File("/proc/sys/kernel/random/boot_id").readText() }
        .onFailure { L.w("Startup", "no kernel boot id: ${it.message}") }.getOrNull()

    /** Forgotten when root is turned off: whether it lasts has to be shown again. */
    val rootBoots = app.mcleaner.domain.RootBoots(app.mcleaner.domain.StringSets.of(prefs), ::kernelBootId)

    /** Said once in this start of the unit that root is gone. True only the first time; [clearRootLoss] when it is back. */
    fun firstRootLoss(): Boolean {
        val boot = kernelBootId()?.trim() ?: "?"
        if (prefs.getString(KEY_ROOT_LOSS, null) == boot) return false
        prefs.edit().putString(KEY_ROOT_LOSS, boot).apply()
        return true
    }

    fun clearRootLoss() = prefs.edit().remove(KEY_ROOT_LOSS).apply()

    /** adbd has accepted MCleaner's key; see [app.mcleaner.privileged.AdbPrivileged]. */
    var adbKnown: Boolean
        get() = prefs.getBoolean(KEY_ADB_KNOWN, false)
        set(value) = prefs.edit().putBoolean(KEY_ADB_KNOWN, value).apply()

    /** How the last «Включить root» failed (RootState name); null after a success. */
    var rootFailure: String?
        get() = prefs.getString(KEY_ROOT_FAILURE, null)
        set(value) = prefs.edit().putString(KEY_ROOT_FAILURE, value).apply()

    val lastStartedBoot: Int? get() = prefs.getInt(KEY_BOOT, -1).takeIf { it >= 0 }
    val lastTrigger: String? get() = prefs.getString(KEY_TRIGGER, null)

    fun markStarted(boot: Int?, trigger: String) {
        prefs.edit().putInt(KEY_BOOT, boot ?: -1).putString(KEY_TRIGGER, trigger).apply()
    }

    private companion object {
        const val KEY_BOOT = "last_started_boot"
        const val KEY_TRIGGER = "last_trigger"
        const val KEY_ADB_KNOWN = "adb_known"
        const val KEY_ROOT_FAILURE = "root_failure"
        const val KEY_ROOT_LOSS = "root_loss_told"
    }
}
