package app.mcleaner.core.junk

import app.mcleaner.core.i18n.tr

enum class JunkCategory {
    APK, LOGS, TEMP, THUMBNAILS, EMPTY_DIRS, LEFTOVERS, KEPT_DATA;

    val title: String
        get() = when (this) {
            APK -> tr("Установочные файлы APK", "APK installers")
            LOGS -> tr("Логи", "Logs")
            TEMP -> tr("Временные файлы", "Temporary files")
            THUMBNAILS -> tr("Миниатюры", "Thumbnails")
            EMPTY_DIRS -> tr("Пустые папки", "Empty folders")
            LEFTOVERS -> tr("Остатки удалённых приложений", "Leftovers of removed apps")
            KEPT_DATA -> tr("Приложения, удалённые с сохранением данных", "Apps removed with their data kept")
        }
}

/** [whitelisted]: the folder of a removed app that is in the whitelist: shown, but never picked automatically. */
data class JunkItem(val path: String, val sizeBytes: Long, val category: JunkCategory, val whitelisted: Boolean = false)

object JunkClassifier {
    private val logSuffix = Regex("""\.log(\.\d+)?$""")

    /** Standard folders at the storage root: apps (camera, music, downloads) expect them, even when empty. */
    private val standardRootDirs = setOf(
        "alarms", "audiobooks", "dcim", "documents", "download", "movies", "music", "notifications",
        "pictures", "podcasts", "recordings", "ringtones", "screenshots",
    )

    /** [topLevel]: the item sits directly in the storage root. */
    fun classify(path: String, isDirectory: Boolean, isEmptyDir: Boolean, topLevel: Boolean = false): JunkCategory? {
        val p = path.replace('\\', '/').trimEnd('/')
        if ("/Android/obb/" in "$p/") return null
        // MCleaner's own kept versions and data.
        if ("/MCleaner/" in "$p/" || "/Android/data/app.mcleaner/" in "$p/") return null
        // Left by «Проверка без папки» (1.12.0–1.12.2): an app's renamed original and the folder it recreated meanwhile.
        // The test is gone, but a copy someone never put back is still their data.
        if (".mcleaner-bak-" in p || ".mcleaner-new-" in p) return null
        if (isDirectory && topLevel && p.substringAfterLast('/').lowercase() in standardRootDirs) return null
        if (isDirectory) {
            // Android/, Android/data, Android/media look empty to apps on Android 11 but are system dirs.
            if (p.endsWith("/Android") || p.substringBeforeLast('/').endsWith("/Android")) return null
            // Folders inside an app's own Android/data|media belong to it: it may not create a removed one again
            // (car apps among them), and an empty folder frees nothing.
            if ("/Android/data/" in p || "/Android/media/" in p) return null
            return if (isEmptyDir) JunkCategory.EMPTY_DIRS else null
        }
        val name = p.substringAfterLast('/').lowercase()
        val appLogs = "/logs/" in p.lowercase() && ("/Android/data/" in p || "/Android/media/" in p)
        return when {
            name.endsWith(".apk") || name.endsWith(".apks") -> JunkCategory.APK
            "/.thumbnails/" in p -> JunkCategory.THUMBNAILS
            logSuffix.containsMatchIn(name) || appLogs -> JunkCategory.LOGS
            name.endsWith(".tmp") || name.endsWith(".temp") || name.startsWith("~$") || "/.tmp/" in p -> JunkCategory.TEMP
            else -> null
        }
    }
}
