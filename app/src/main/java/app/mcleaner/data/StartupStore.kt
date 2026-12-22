package app.mcleaner.data

import android.content.Context
import android.provider.Settings

/** Which boot MCleaner last started in on its own, and through which signal. */
class StartupStore(private val context: Context) {
    private val prefs = context.getSharedPreferences("startup", Context.MODE_PRIVATE)

    /** Settings.Global.BOOT_COUNT: grows by one with every boot of the unit; null if the firmware hides it. */
    fun bootCount(): Int? = app.mcleaner.core.policy.StartupGate.bootKey(
        runCatching { Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1) }.getOrDefault(-1).takeIf { it >= 0 },
        runCatching { java.io.File("/proc/sys/kernel/random/boot_id").readText() }.getOrNull(),
    )

    /** The last few boots in which own root worked (see ShizukuRemoval). */
    val rootBoots: Set<Int> get() = prefs.getStringSet(KEY_ROOT_BOOTS, emptySet()).orEmpty().mapNotNull { it.toIntOrNull() }.toSet()

    fun markRootWorked() {
        val boot = bootCount() ?: return
        if (boot !in rootBoots) prefs.edit().putStringSet(KEY_ROOT_BOOTS, (rootBoots + boot).sorted().takeLast(5).map { it.toString() }.toSet()).apply()
    }

    /** Root was turned off: whether it lasts has to be shown again. */
    fun forgetRootBoots() = prefs.edit().remove(KEY_ROOT_BOOTS).apply()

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
        const val KEY_ROOT_FAILURE = "root_failure"
        const val KEY_ROOT_BOOTS = "root_boots"
    }
}
