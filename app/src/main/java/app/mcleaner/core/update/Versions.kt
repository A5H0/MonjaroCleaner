package app.mcleaner.core.update

import app.mcleaner.core.junk.ExcludedFolders
import app.mcleaner.privileged.shellQuote
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Downloaded APKs are stored as `MCleaner-<version>.apk`. */
object ApkFiles {
    private val name = Regex("""^MCleaner-(\d+(?:\.\d+)*)\.apk$""")

    fun versionOf(fileName: String): String? = name.find(fileName)?.groupValues?.get(1)

    fun nameOf(version: String) = "MCleaner-$version.apk"

    /** Versions to remove so that only the [keep] newest stay. */
    fun toDelete(versions: List<String>, keep: Int): List<String> =
        versions.sortedWith { a, b -> Version.compare(b, a) }.drop(keep)
}

data class VersionEntry(
    val version: String,
    /** Newer than the installed one: a normal update; otherwise a rollback. */
    val newer: Boolean,
    val onDevice: Boolean,
    /** Present when the version is published on GitHub. */
    val release: ReleaseInfo?,
    /** False below [VersionCatalog.MIN_INSTALLABLE]: such a version could never update itself again. */
    val installable: Boolean = true,
)

object VersionCatalog {
    /** First version that restores settings from the backup file after a reinstall. */
    const val RESTORE_SINCE = "1.2.1" // 1.2.0 on Android 9 could overwrite the backup with defaults

    fun restoresSettings(version: String) = !Version.isNewer(RESTORE_SINCE, version)

    /** Oldest version that can update itself on Android 9; older ones are listed but not offered. */
    const val MIN_INSTALLABLE = "1.2.2"

    fun merge(local: Set<String>, remote: List<ReleaseInfo>, current: String): List<VersionEntry> {
        val byVersion = remote.associateBy { it.version }
        return (local + byVersion.keys)
            .filter { Version.parse(it) != null && (Version.isNewer(it, current) || Version.isNewer(current, it)) }
            .map { VersionEntry(it, Version.isNewer(it, current), it in local, byVersion[it], !Version.isNewer(MIN_INSTALLABLE, it)) }
            .sortedWith { a, b -> Version.compare(b.version, a.version) }
    }
}

/** What survives a reinstall (`/sdcard/MCleaner/settings.json`) and what export/import carries. */
data class BackupData(
    val whitelist: Set<String>,
    val frozen: Set<String>,
    val autoBoost: Boolean,
    val stopGoogle: Boolean,
    /** 0 = off. Added in 1.4.0, older files read as off. */
    val scheduleMinutes: Int = 0,
    val lowMemoryAlert: Boolean = false,
    val lowMemoryPercent: Int = 15,
    val shizukuAutostart: Boolean = false,
    /** Added in 1.6.0: run in the background and start with the head unit. Older files read as on. */
    val keepRunning: Boolean = true,
    /** Added in 1.7.0. */
    val gentleTrim: Boolean = true,
    val noBackground: Set<String> = emptySet(),
    val weeklyMaintenance: Boolean = false,
    /** Added in 1.10.0: apps kept from starting with the unit. */
    val noAutostart: Set<String> = emptySet(),
    /** Added in 1.16.0: an [app.mcleaner.core.junk.AutoCleanFrequency] name. */
    val autoClean: String = "OFF",
    val autoCleanSystemLogs: Boolean = false,
    /** Added in 1.12.0: [app.mcleaner.core.i18n.Language] and [app.mcleaner.data.ThemeMode] names; null = keep. */
    val language: String? = null,
    val theme: String? = null,
    /** Added after 1.15.0: folders kept out of file cleanup (absolute paths). */
    val excludedFolders: Set<String> = emptySet(),
)

object SettingsBackup {
    private const val FORMAT = 1

    /** More than any head unit has installed; bounds what a foreign file can push into the settings. */
    const val MAX_PACKAGES = 500

    fun encode(d: BackupData): String = JSONObject()
        .put("format", FORMAT)
        .put("whitelist", JSONArray(d.whitelist.sorted()))
        .put("frozen", JSONArray(d.frozen.sorted()))
        .put("autoBoost", d.autoBoost)
        .put("stopGoogle", d.stopGoogle)
        .put("scheduleMinutes", d.scheduleMinutes)
        .put("lowMemoryAlert", d.lowMemoryAlert)
        .put("lowMemoryPercent", d.lowMemoryPercent)
        .put("shizukuAutostart", d.shizukuAutostart)
        .put("keepRunning", d.keepRunning)
        .put("gentleTrim", d.gentleTrim)
        .put("noBackground", JSONArray(d.noBackground.sorted()))
        .put("weeklyMaintenance", d.weeklyMaintenance)
        .put("noAutostart", JSONArray(d.noAutostart.sorted()))
        .put("autoClean", d.autoClean)
        .put("autoCleanSystemLogs", d.autoCleanSystemLogs)
        .put("excludedFolders", JSONArray(d.excludedFolders.sorted()))
        .apply {
            d.language?.let { put("language", it) }
            d.theme?.let { put("theme", it) }
        }
        .toString(2)

    fun decode(text: String): BackupData? = try {
        val o = JSONObject(text)
        if (o.optInt("format") != FORMAT || !o.has("whitelist")) {
            null
        } else {
            BackupData(
                whitelist = o.packages("whitelist"),
                frozen = o.packages("frozen"),
                autoBoost = o.optBoolean("autoBoost", false),
                stopGoogle = o.optBoolean("stopGoogle", false),
                scheduleMinutes = o.optInt("scheduleMinutes", 0).coerceIn(0, 24 * 60),
                lowMemoryAlert = o.optBoolean("lowMemoryAlert", false),
                lowMemoryPercent = o.optInt("lowMemoryPercent", 15).coerceIn(5, 50),
                shizukuAutostart = o.optBoolean("shizukuAutostart", false),
                keepRunning = o.optBoolean("keepRunning", true),
                gentleTrim = o.optBoolean("gentleTrim", true),
                noBackground = if (o.has("noBackground")) o.packages("noBackground") else emptySet(),
                weeklyMaintenance = o.optBoolean("weeklyMaintenance", false),
                noAutostart = if (o.has("noAutostart")) o.packages("noAutostart") else emptySet(),
                autoClean = app.mcleaner.core.junk.AutoCleanFrequency.of(o.optString("autoClean")).name,
                autoCleanSystemLogs = o.optBoolean("autoCleanSystemLogs", false),
                language = o.optString("language").takeIf { it in LANGUAGES },
                theme = o.optString("theme").takeIf { it in THEMES },
                excludedFolders = o.folders("excludedFolders"),
            )
        }
    } catch (_: JSONException) {
        null
    }

    private val LANGUAGES = setOf("RU", "EN", "AR")
    private val THEMES = setOf("SYSTEM", "LIGHT", "DARK")

    private val packageName = Regex("""^[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z][A-Za-z0-9_]*)+$""")

    /** Absolute folder paths only, at most [ExcludedFolders.MAX]. */
    private fun JSONObject.folders(key: String): Set<String> {
        val a = optJSONArray(key) ?: return emptySet()
        return (0 until a.length()).asSequence()
            .mapNotNull { (a.opt(it) as? String)?.let(ExcludedFolders::normalize) }
            .distinct().take(ExcludedFolders.MAX).toSet()
    }

    /** Package names only (the file is writable by any app with storage access), at most [MAX_PACKAGES]. */
    private fun JSONObject.packages(key: String): Set<String> {
        val a = optJSONArray(key) ?: return emptySet()
        return (0 until a.length()).asSequence()
            .mapNotNull { a.opt(it) as? String }
            .filter { it.length <= 255 && packageName.matches(it) }
            .distinct().take(MAX_PACKAGES).toSet()
    }
}

/** Shell for a rollback on a non-debuggable build: uninstall, install the old APK, fall back to the current one. */
object RollbackScript {
    fun reinstallSteps(target: String, current: String, pkg: String, component: String): String =
        "sleep 2; pm uninstall ${shellQuote(pkg)}; " +
            "pm install -r ${shellQuote(target)} || pm install -r ${shellQuote(current)}; " +
            "am start -n ${shellQuote(component)}; rm -f ${shellQuote(target)} ${shellQuote(current)}"

    /**
     * Install [staged] over the current version and, on success, start MCleaner again: the install kills
     * MCleaner, so the restart must come from this separate shell. The pm output lands in [result],
     * which MCleaner polls to notice a failure while it is still alive.
     */
    fun installAndRestart(staged: String, result: String, component: String, downgrade: Boolean): String =
        "pm install -r ${if (downgrade) "-d " else ""}${shellQuote(staged)} > ${shellQuote(result)} 2>&1; " +
            "if grep -q Success ${shellQuote(result)}; then am start -n ${shellQuote(component)}; rm -f ${shellQuote(staged)}; fi"

    /** Runs [script] in its own session so it outlives MCleaner (which the script uninstalls). */
    fun detached(script: String): String = "setsid sh -c ${shellQuote(script)} </dev/null >/dev/null 2>&1 &"
}

fun ReleaseParser.parseList(json: String): List<ReleaseInfo> = try {
    val a = JSONArray(json)
    (0 until a.length()).mapNotNull { parse(a.getJSONObject(it).toString()) }
} catch (_: JSONException) {
    emptyList()
}

/** Daily copies in `/sdcard/MCleaner/backup`: the settings as they were before the first change of that day. */
object BackupCopies {
    const val KEEP = 10
    private val pattern = Regex("""^settings-(\d{8})\.json$""")

    fun name(day: String) = "settings-$day.json"
    fun dayOf(fileName: String): String? = pattern.find(fileName)?.groupValues?.get(1)
    fun label(day: String) = "${day.substring(6, 8)}.${day.substring(4, 6)}.${day.substring(0, 4)}"
    fun newestFirst(names: Collection<String>): List<String> = names.filter { dayOf(it) != null }.sortedDescending()
    /**
     * Head units often boot with the clock in the past until GPS or network sets it; a copy named by such a
     * day would be reused for every such boot and sort as the oldest. 1.12.0 is from December 2026.
     */
    fun plausibleDay(day: String) = day >= "20250101"

    fun toPrune(names: Collection<String>): List<String> = newestFirst(names).drop(KEEP).sorted()
}
