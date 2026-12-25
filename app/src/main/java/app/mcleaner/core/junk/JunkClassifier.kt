package app.mcleaner.core.junk

import app.mcleaner.core.i18n.tr

enum class JunkCategory {
    APK, LOGS, TEMP, THUMBNAILS, EMPTY_DIRS, ADS, TRASH, SYSTEM_LOGS, NET_CAPTURES, LEFTOVERS, KEPT_DATA;

    val title: String
        get() = when (this) {
            APK -> tr("Установочные файлы APK", "APK installers")
            LOGS -> tr("Логи", "Logs")
            TEMP -> tr("Временные файлы", "Temporary files")
            THUMBNAILS -> tr("Миниатюры", "Thumbnails")
            EMPTY_DIRS -> tr("Пустые папки", "Empty folders")
            ADS -> tr("Рекламные папки", "Ad folders")
            TRASH -> tr("Корзины и потерянные файлы", "Trash and lost files")
            SYSTEM_LOGS -> tr("Старые логи системы", "Old system logs")
            NET_CAPTURES -> tr("Записи сетевого трафика", "Network traffic captures")
            LEFTOVERS -> tr("Остатки удалённых приложений", "Leftovers of removed apps")
            KEPT_DATA -> tr("Приложения, удалённые с сохранением данных", "Apps removed with their data kept")
        }
}

/** [whitelisted]: the folder of a removed app that is in the whitelist: shown, but never picked automatically. */
data class JunkItem(val path: String, val sizeBytes: Long, val category: JunkCategory, val whitelisted: Boolean = false)

object JunkClassifier {
    private val logSuffix = Regex("""\.log(\.\d+|\.bak|\.old)?$""")

    /** Heap dumps, bug reports and copies of tombstones; matched on the lower-case name. */
    private val dumpName = Regex("""^(.+\.hprof|bugreport-.+\.(zip|txt)|tombstone_\d+(\.pb)?)$""")

    /** Crash reports apps write into their own folder: the folder says «crash», the file is a text or a dump. */
    private val crashDir = Regex("""/(crash|crashes|crash_?logs?|crash_?reports?|tombstones)/""")
    private val crashFile = Regex("""\.(txt|log|dmp|trace|gz)$""")

    /** Folders that are trash whatever they hold. `Trash` without the dot may be the user's own folder. */
    private val trashDir = Regex("""/(\.trash|\.trash-\d+|\.trashes|\.trashbin|\.recycle|\.recyclebin|[$]recycle\.bin)/""")

    /** At the storage root only: what fsck recovered after a power loss. */
    private val lostDirs = setOf("lost.dir", "lostdir")

    /**
     * Folders ad and tracking libraries make at the storage root, by exact name (SD Maid's «Advertisements» list
     * without `adhub` and `ppy_cross`, which may be anything, plus Alibaba/Umeng and Baidu device-id stores).
     * They hold cached banners and ids, and the libraries make them again.
     */
    private val adDirs = setOf(
        ".adcache", ".mologiq", ".adcenix", "applifiervideocache", "applifierimagecache", "burstlyvideocache",
        "burstlyimagecache", "unityadsvideocache", "unityadsimagecache", "__chartboost", ".chartboost",
        ".utsystemconfig", ".datastorage",
    )
    private val mobvista = Regex("""^\.mobvista\d+$""")

    /** Standard folders at the storage root: apps (camera, music, downloads) expect them, even when empty. */
    private val standardRootDirs = setOf(
        "alarms", "audiobooks", "dcim", "documents", "download", "movies", "music", "notifications",
        "pictures", "podcasts", "recordings", "ringtones", "screenshots",
    )

    /**
     * [topLevel]: the item sits directly in the storage root. [root]: the storage root; folders known by their
     * place there (lost files, ad folders, bug reports) are only recognised when it is given.
     */
    fun classify(path: String, isDirectory: Boolean, isEmptyDir: Boolean, topLevel: Boolean = false, root: String? = null): JunkCategory? {
        val p = path.replace('\\', '/').trimEnd('/')
        if ("/Android/obb/" in "$p/") return null
        // MCleaner's own kept versions and data.
        if ("/MCleaner/" in "$p/" || "/Android/data/app.mcleaner/" in "$p/") return null
        // Left by «Проверка без папки» (1.12.0–1.12.2): an app's renamed original and the folder it recreated meanwhile.
        // The test is gone, but a copy someone never put back is still their data.
        if (".mcleaner-bak-" in p || ".mcleaner-new-" in p) return null
        if (isDirectory && topLevel && p.substringAfterLast('/').lowercase() in standardRootDirs) return null
        val lower = p.lowercase()
        val fromRoot = root?.trimEnd('/')?.lowercase()?.let { r -> if (lower.startsWith("$r/")) lower.removePrefix("$r/") else null }.orEmpty()
        val top = fromRoot.substringBefore('/')
        // First: a log or an installer inside a trash folder is trash, not a log.
        if (top in lostDirs || trashDir.containsMatchIn(if (isDirectory) "$lower/" else lower)) return if (isDirectory) null else JunkCategory.TRASH
        if (isDirectory) {
            // Android/, Android/data, Android/media look empty to apps on Android 11 but are system dirs.
            if (p.endsWith("/Android") || p.substringBeforeLast('/').endsWith("/Android")) return null
            // Folders inside an app's own Android/data|media belong to it: it may not create a removed one again
            // (car apps among them), and an empty folder frees nothing.
            if ("/Android/data/" in p || "/Android/media/" in p) return null
            return if (isEmptyDir) JunkCategory.EMPTY_DIRS else null
        }
        val name = lower.substringAfterLast('/')
        val inApp = "/Android/data/" in p || "/Android/media/" in p
        val appLogs = inApp && ("/logs/" in lower || (crashDir.containsMatchIn(lower) && crashFile.containsMatchIn(name)))
        val inTopDir = '/' in fromRoot
        if (inTopDir && (top in adDirs || mobvista.matches(top) || fromRoot.startsWith("backups/.systemconfig/"))) return JunkCategory.ADS
        val vendorLogs = inTopDir && (top == "mipushlog" || fromRoot.startsWith("tencent/micromsg/xlog/"))
        return when {
            name.endsWith(".apk") || name.endsWith(".apks") -> JunkCategory.APK
            "/.thumbnails/" in p -> JunkCategory.THUMBNAILS
            logSuffix.containsMatchIn(name) || dumpName.matches(name) || appLogs || vendorLogs -> JunkCategory.LOGS
            name.endsWith(".tmp") || name.endsWith(".temp") || name.startsWith("~$") || "/.tmp/" in p -> JunkCategory.TEMP
            else -> null
        }
    }
}
