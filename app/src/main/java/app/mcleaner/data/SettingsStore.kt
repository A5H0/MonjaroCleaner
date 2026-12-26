package app.mcleaner.data

import android.content.Context
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import app.mcleaner.core.junk.AutoCleanFrequency
import app.mcleaner.core.junk.AutoCleanResult
import app.mcleaner.core.junk.ExcludedFolders
import app.mcleaner.core.update.BackupData
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

data class Settings(
    val whitelist: Set<String>,
    val autoBoost: Boolean,
    val stopGoogle: Boolean,
    val frozen: Set<String>,
    val lastAutoBoostMs: Long?,
    /** Boost every N minutes while the head unit is on; 0 = off. */
    val scheduleMinutes: Int = 0,
    val lowMemoryAlert: Boolean = false,
    val lowMemoryPercent: Int = 15,
    /** Start Shizuku through network ADB after reboots (needs network ADB kept on by the firmware). */
    val shizukuAutostart: Boolean = false,
    /** Foreground service: started with the head unit, keeps MCleaner (and its watchers) running. */
    val keepRunning: Boolean = true,
    /** «Мягкое ускорение»: apps that keep running are asked to free memory during a boost. */
    val gentleTrim: Boolean = true,
    /** «Без фона»: background work restricted (appops RUN_ANY_IN_BACKGROUND ignore). */
    val noBackground: Set<String> = emptySet(),
    /** Compile apps and trim storage once a week. */
    val weeklyMaintenance: Boolean = false,
    val lastMaintenanceMs: Long? = null,
    /** «Автозапуск» off: MCleaner keeps these apps force-stopped, so they get no start signals. */
    val noAutostart: Set<String> = emptySet(),
    /** «Логи системы»: the firmware's logcat_sdcard writer is kept stopped after each start. Not in backups. */
    val systemLogOff: Boolean = false,
    /** Own root instead of Shizuku. Not in the backup: the root manager gives it to this install only. */
    val rootEnabled: Boolean = false,
    /** Remove Shizuku by itself once root has lasted through a restart; null: not asked yet. Not in the backup either. */
    val removeShizuku: Boolean? = null,
    /** «Чистить мусор автоматически», and whether old system logs go too. */
    val autoClean: AutoCleanFrequency = AutoCleanFrequency.OFF,
    val autoCleanSystemLogs: Boolean = false,
    /** The last run that finished: the schedule counts from it. */
    val lastAutoCleanMs: Long? = null,
    /** The last run, failed ones too: for the screen. */
    val lastAutoClean: AutoCleanResult? = null,
    /** Folders kept out of file cleanup (absolute paths); apps are protected by [whitelist]. */
    val excludedFolders: Set<String> = emptySet(),
) {
    fun toBackup() = BackupData(
        whitelist = whitelist, frozen = frozen, autoBoost = autoBoost, stopGoogle = stopGoogle,
        scheduleMinutes = scheduleMinutes, lowMemoryAlert = lowMemoryAlert, lowMemoryPercent = lowMemoryPercent,
        shizukuAutostart = shizukuAutostart, keepRunning = keepRunning,
        gentleTrim = gentleTrim, noBackground = noBackground, weeklyMaintenance = weeklyMaintenance,
        noAutostart = noAutostart, autoClean = autoClean.name, autoCleanSystemLogs = autoCleanSystemLogs,
        excludedFolders = excludedFolders,
    )
}

private val Context.dataStore by preferencesDataStore(name = "settings")

class SettingsStore(private val context: Context) {

    val settings: Flow<Settings> = context.dataStore.data.map { it.toSettings() }

    suspend fun current(): Settings = settings.first()

    /**
     * A change made by the user. Also marks the install initialized: a backup restored later (once storage
     * access appears) must not overwrite what the user has already chosen on this install.
     */
    private suspend fun userEdit(block: (MutablePreferences) -> Unit) = context.dataStore.edit { p ->
        block(p)
        p[INITIALIZED] = true
    }

    suspend fun setWhitelisted(pkg: String, on: Boolean) = userEdit { p ->
        val cur = p[WHITELIST] ?: DEFAULT_WHITELIST
        p[WHITELIST] = if (on) cur + pkg else cur - pkg
    }

    suspend fun resetWhitelist() = userEdit { it[WHITELIST] = DEFAULT_WHITELIST }

    /** False when [path] is not a usable folder path or the list is full. */
    suspend fun addExcludedFolder(path: String): Boolean {
        val folder = ExcludedFolders.normalize(path) ?: return false
        var added = false
        userEdit { p ->
            val cur = p[EXCLUDED_FOLDERS] ?: emptySet()
            if (folder in cur) {
                added = true
            } else if (cur.size < ExcludedFolders.MAX) {
                p[EXCLUDED_FOLDERS] = cur + folder
                added = true
            }
        }
        return added
    }

    suspend fun removeExcludedFolder(path: String) = userEdit { p ->
        p[EXCLUDED_FOLDERS] = (p[EXCLUDED_FOLDERS] ?: emptySet()) - path
    }

    suspend fun setAutoBoost(on: Boolean) = userEdit { it[AUTO_BOOST] = on }

    suspend fun setStopGoogle(on: Boolean) = userEdit { it[STOP_GOOGLE] = on }

    suspend fun setScheduleMinutes(minutes: Int) = userEdit { it[SCHEDULE_MIN] = minutes }

    suspend fun setLowMemoryAlert(on: Boolean) = userEdit { it[LOW_MEM] = on }

    suspend fun setLowMemoryPercent(percent: Int) = userEdit { it[LOW_MEM_PCT] = percent }

    suspend fun setShizukuAutostart(on: Boolean) = context.dataStore.edit { it[SHIZUKU_AUTOSTART] = on }

    suspend fun setKeepRunning(on: Boolean) = userEdit { it[KEEP_RUNNING] = on }

    suspend fun setGentleTrim(on: Boolean) = userEdit { it[GENTLE_TRIM] = on }

    suspend fun setNoBackground(pkg: String, on: Boolean) = userEdit { p ->
        val cur = p[NO_BACKGROUND] ?: emptySet()
        p[NO_BACKGROUND] = if (on) cur + pkg else cur - pkg
    }

    suspend fun setWeeklyMaintenance(on: Boolean) = userEdit { it[WEEKLY_MAINT] = on }

    suspend fun setNoAutostart(pkg: String, off: Boolean) = userEdit { p ->
        val cur = p[NO_AUTOSTART] ?: emptySet()
        p[NO_AUTOSTART] = if (off) cur + pkg else cur - pkg
    }

    suspend fun setSystemLogOff(off: Boolean) = userEdit { it[SYSTEM_LOG_OFF] = off }

    suspend fun setRootEnabled(on: Boolean) = context.dataStore.edit { it[ROOT_ENABLED] = on }

    suspend fun setRemoveShizuku(answer: Boolean?) = context.dataStore.edit { if (answer == null) it.remove(REMOVE_SHIZUKU) else it[REMOVE_SHIZUKU] = answer }

    suspend fun setAutoClean(frequency: AutoCleanFrequency) = userEdit { it[AUTO_CLEAN] = frequency.name }

    suspend fun setAutoCleanSystemLogs(on: Boolean) = userEdit { it[AUTO_CLEAN_SYSLOGS] = on }

    /** A failed run is shown, but does not count: the next check tries again. */
    suspend fun setLastAutoClean(r: AutoCleanResult) = context.dataStore.edit {
        it[LAST_AUTO_CLEAN_RESULT] = r.encode()
        if (r.error == null) it[LAST_AUTO_CLEAN] = r.timeMs
    }

    suspend fun setLastMaintenance(ms: Long) = context.dataStore.edit { it[LAST_MAINT] = ms }

    /**
     * Import from a file (another car or an older export). The frozen list is not applied: it describes that
     * particular head unit.
     */
    suspend fun applyImport(d: BackupData) = context.dataStore.edit { p ->
        p[WHITELIST] = d.whitelist
        p[AUTO_BOOST] = d.autoBoost
        p[STOP_GOOGLE] = d.stopGoogle
        p[SCHEDULE_MIN] = d.scheduleMinutes
        p[LOW_MEM] = d.lowMemoryAlert
        p[LOW_MEM_PCT] = d.lowMemoryPercent
        p[SHIZUKU_AUTOSTART] = d.shizukuAutostart
        p[KEEP_RUNNING] = d.keepRunning
        p[GENTLE_TRIM] = d.gentleTrim
        p[NO_BACKGROUND] = d.noBackground
        p[WEEKLY_MAINT] = d.weeklyMaintenance
        p[NO_AUTOSTART] = d.noAutostart
        p[AUTO_CLEAN] = d.autoClean
        p[AUTO_CLEAN_SYSLOGS] = d.autoCleanSystemLogs
        p[EXCLUDED_FOLDERS] = d.excludedFolders
        p[INITIALIZED] = true
    }

    suspend fun addFrozen(pkg: String) = userEdit { it[FROZEN] = (it[FROZEN] ?: emptySet()) + pkg }

    suspend fun removeFrozen(pkg: String) = userEdit { it[FROZEN] = (it[FROZEN] ?: emptySet()) - pkg }

    /** Whether this install already took its settings (from the backup file or as defaults). */
    suspend fun isInitialized(): Boolean = context.dataStore.data.first()[INITIALIZED] == true

    /**
     * First run of this install: take settings from the backup (if any) and mark the install initialized.
     * The frozen list is not restored: settings.json is on shared storage (writable by other apps on Android 9),
     * so which apps are disabled must come only from this install's own actions.
     */
    suspend fun initialize(backup: BackupData?): Boolean {
        var applied = false
        context.dataStore.edit { p ->
            if (p[INITIALIZED] == true) return@edit
            applied = backup != null
            if (backup != null) {
                p[WHITELIST] = backup.whitelist
                p[AUTO_BOOST] = backup.autoBoost
                p[STOP_GOOGLE] = backup.stopGoogle
                p[SCHEDULE_MIN] = backup.scheduleMinutes
                p[LOW_MEM] = backup.lowMemoryAlert
                p[LOW_MEM_PCT] = backup.lowMemoryPercent
                p[SHIZUKU_AUTOSTART] = backup.shizukuAutostart
                p[KEEP_RUNNING] = backup.keepRunning
                p[GENTLE_TRIM] = backup.gentleTrim
                p[NO_BACKGROUND] = backup.noBackground
                p[WEEKLY_MAINT] = backup.weeklyMaintenance
                p[NO_AUTOSTART] = backup.noAutostart
                p[AUTO_CLEAN] = backup.autoClean
                p[AUTO_CLEAN_SYSLOGS] = backup.autoCleanSystemLogs
                p[EXCLUDED_FOLDERS] = backup.excludedFolders
            }
            p[INITIALIZED] = true
        }
        return applied
    }

    suspend fun setLastAutoBoost(ms: Long) = context.dataStore.edit { it[LAST_AUTO] = ms }

    private fun Preferences.toSettings() = Settings(
        whitelist = this[WHITELIST] ?: DEFAULT_WHITELIST,
        autoBoost = this[AUTO_BOOST] ?: false,
        stopGoogle = this[STOP_GOOGLE] ?: false,
        frozen = this[FROZEN] ?: emptySet(),
        lastAutoBoostMs = this[LAST_AUTO],
        scheduleMinutes = this[SCHEDULE_MIN] ?: 0,
        lowMemoryAlert = this[LOW_MEM] ?: false,
        lowMemoryPercent = this[LOW_MEM_PCT] ?: 15,
        shizukuAutostart = this[SHIZUKU_AUTOSTART] ?: false,
        keepRunning = this[KEEP_RUNNING] ?: true,
        gentleTrim = this[GENTLE_TRIM] ?: true,
        noBackground = this[NO_BACKGROUND] ?: emptySet(),
        weeklyMaintenance = this[WEEKLY_MAINT] ?: false,
        lastMaintenanceMs = this[LAST_MAINT],
        noAutostart = this[NO_AUTOSTART] ?: emptySet(),
        systemLogOff = this[SYSTEM_LOG_OFF] ?: false,
        rootEnabled = this[ROOT_ENABLED] ?: false,
        removeShizuku = this[REMOVE_SHIZUKU],
        autoClean = AutoCleanFrequency.of(this[AUTO_CLEAN]),
        autoCleanSystemLogs = this[AUTO_CLEAN_SYSLOGS] ?: false,
        lastAutoCleanMs = this[LAST_AUTO_CLEAN],
        lastAutoClean = AutoCleanResult.decode(this[LAST_AUTO_CLEAN_RESULT]),
        excludedFolders = this[EXCLUDED_FOLDERS] ?: emptySet(),
    )

    companion object {
        /** Shizuku is not here: it is protected without the list (BoostPolicy.isAccessApp). */
        val DEFAULT_WHITELIST = setOf(
            "com.google.android.apps.maps",
            "ru.yandex.yandexnavi",
            "com.andrerinas.openheadunit", // GAuto
            "com.shihab.diplay", // DiPlay geely-fixes build
            "app.morphe.android.apps.youtube.music",
            // MicroG: the account of the Morphe apps, by Morphe or ReVanced (MicroG RE).
            "app.morphe.android.gms",
            "app.revanced.android.gms",
        )
        private val WHITELIST = stringSetPreferencesKey("whitelist")
        private val AUTO_BOOST = booleanPreferencesKey("auto_boost")
        private val STOP_GOOGLE = booleanPreferencesKey("stop_google")
        private val FROZEN = stringSetPreferencesKey("frozen")
        private val LAST_AUTO = longPreferencesKey("last_auto_boost")
        private val INITIALIZED = booleanPreferencesKey("initialized")
        private val SCHEDULE_MIN = intPreferencesKey("schedule_minutes")
        private val LOW_MEM = booleanPreferencesKey("low_memory_alert")
        private val LOW_MEM_PCT = intPreferencesKey("low_memory_percent")
        private val SHIZUKU_AUTOSTART = booleanPreferencesKey("shizuku_autostart")
        private val KEEP_RUNNING = booleanPreferencesKey("keep_running")
        private val GENTLE_TRIM = booleanPreferencesKey("gentle_trim")
        private val NO_BACKGROUND = stringSetPreferencesKey("no_background")
        private val WEEKLY_MAINT = booleanPreferencesKey("weekly_maintenance")
        private val LAST_MAINT = longPreferencesKey("last_maintenance")
        private val NO_AUTOSTART = stringSetPreferencesKey("no_autostart")
        private val SYSTEM_LOG_OFF = booleanPreferencesKey("system_log_off")
        private val ROOT_ENABLED = booleanPreferencesKey("root_enabled")
        private val REMOVE_SHIZUKU = booleanPreferencesKey("remove_shizuku")
        private val AUTO_CLEAN = stringPreferencesKey("auto_clean")
        private val AUTO_CLEAN_SYSLOGS = booleanPreferencesKey("auto_clean_system_logs")
        private val LAST_AUTO_CLEAN = longPreferencesKey("last_auto_clean")
        private val LAST_AUTO_CLEAN_RESULT = stringPreferencesKey("last_auto_clean_result")
        private val EXCLUDED_FOLDERS = stringSetPreferencesKey("excluded_folders")
    }
}
