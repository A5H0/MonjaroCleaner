package app.mcleaner.core.junk

import app.mcleaner.core.i18n.tr

/** What the automatic cleanup may delete without asking: less than what «Найти мусор» selects. */
object AutoJunk {
    private val SAFE = setOf(JunkCategory.LOGS, JunkCategory.TEMP, JunkCategory.THUMBNAILS, JunkCategory.EMPTY_DIRS)

    /** Folders the Monjaro's firmware keeps at the storage root (app-files.txt, 2026-12-22), lower case. */
    private val CAR_FOLDERS = setOf("xui", "dimmenu", "kanzi", "vr", "data", "bluetooth")

    /** An app's `logs` or `crash` folder may hold trips or game levels: only files named like logs go unasked. */
    private val logName = Regex("""(\.(log|log\.(\d+|bak|old)|txt|dmp|trace|hprof|xlog)|^bugreport-.+\.zip|^tombstone_\d+(\.pb)?)$""")

    /**
     * [keep]: whitelisted apps and apps in use. App cache folders are out: they go as a whole, which is the job of
     * «Ускорить». So are empty folders at the storage root: the firmware makes some and may expect them.
     */
    fun allowed(item: JunkItem, root: String, keep: Set<String>, systemLogs: Boolean): Boolean {
        if (item.category == JunkCategory.SYSTEM_LOGS) return systemLogs && SystemLogJunk.categoryOf(item.path) == JunkCategory.SYSTEM_LOGS
        val base = root.trimEnd('/') + "/"
        if (item.category !in SAFE || !item.path.startsWith(base)) return false
        val rel = item.path.removePrefix(base)
        val top = rel.substringBefore('/').lowercase()
        return when {
            '/' in rel && (top in CAR_FOLDERS || top.startsWith("ecarx") || top.startsWith("geely")) -> false
            '/' !in rel && item.category == JunkCategory.EMPTY_DIRS -> false
            AppCacheFilter.packageOf(item.path) != null -> false
            item.category == JunkCategory.LOGS && !logName.containsMatchIn(rel.substringAfterLast('/').lowercase()) -> false
            else -> !AppCacheFilter.protectedOwner(item.path, keep)
        }
    }
}

/** «Чистить мусор автоматически». */
enum class AutoCleanFrequency(val days: Int) {
    OFF(0), DAILY(1), EVERY_3_DAYS(3), WEEKLY(7), MONTHLY(30);

    val label: String
        get() = when (this) {
            OFF -> tr("Выкл", "Off")
            DAILY -> tr("каждый день", "every day")
            EVERY_3_DAYS -> tr("раз в 3 дня", "every 3 days")
            WEEKLY -> tr("раз в неделю", "every week")
            MONTHLY -> tr("раз в месяц", "every month")
        }

    companion object {
        fun of(name: String?): AutoCleanFrequency = entries.firstOrNull { it.name == name } ?: OFF
    }
}

/**
 * When the automatic cleanup runs. Only the time of the last run is kept: every check compares it with the
 * frequency chosen now, so a run missed while the car was off is simply due at the next start.
 */
object AutoCleanSchedule {
    /** The unit is busiest in the first minutes after a start. */
    const val MIN_UPTIME_MS = 10 * 60_000L
    private const val DAY_MS = 24 * 3600_000L

    /** «Каждый день» with drives at 18:00 and then 15:00 must not skip the second day. */
    private const val EARLY_MS = 4 * 3600_000L

    /** Before 2020: the unit's clock is not set yet (it starts in 1970 or with the firmware's date). */
    const val CLOCK_SET_MS = 1_577_836_800_000L

    /** Null when off. No last run, or one in the future (the clock jumped back): now. */
    fun nextRunMs(frequency: AutoCleanFrequency, lastMs: Long?, nowMs: Long): Long? = when {
        frequency == AutoCleanFrequency.OFF -> null
        lastMs == null || lastMs > nowMs -> nowMs
        else -> lastMs + frequency.days * DAY_MS - EARLY_MS
    }

    fun due(frequency: AutoCleanFrequency, lastMs: Long?, nowMs: Long, uptimeMs: Long): Boolean {
        val next = nextRunMs(frequency, lastMs, nowMs) ?: return false
        return !tooEarly(nowMs, uptimeMs) && nowMs >= next
    }

    /** Whether it is due cannot be told yet, or it is due but the unit is still starting: ask again soon. */
    fun tooEarly(nowMs: Long, uptimeMs: Long): Boolean = uptimeMs < MIN_UPTIME_MS || nowMs < CLOCK_SET_MS

    /** How long a check planned now has to wait for [MIN_UPTIME_MS]. */
    fun startDelayMs(uptimeMs: Long): Long = (MIN_UPTIME_MS - uptimeMs).coerceAtLeast(0)

    /** After a check that came [tooEarly]: right when the wait is over, or a bit later when only the clock is not set. */
    fun tryAgainDelayMs(uptimeMs: Long): Long = startDelayMs(uptimeMs).takeIf { it > 0 } ?: (5 * 60_000L)
}

/** The last automatic cleanup, shown in «Очистка». [error] set: it did not finish and will be tried again. */
data class AutoCleanResult(val timeMs: Long, val files: Int = 0, val bytes: Long = 0, val failed: Int = 0, val error: String? = null) {
    fun encode(): String = listOf(timeMs, files, bytes, failed, error.orEmpty()).joinToString("|")

    fun text(size: (Long) -> String): String = when {
        error != null -> tr("не удалось: $error", "failed: $error") + if (files > 0) "; " + deleted(size) else ""
        files == 0 && failed == 0 -> tr("нечего удалять", "nothing to delete")
        else -> deleted(size) +
            if (failed > 0) tr("; не удалось удалить: $failed", "; could not delete: $failed") else ""
    }

    private fun deleted(size: (Long) -> String) =
        tr("удалено файлов и папок: $files, ${size(bytes)}", "files and folders deleted: $files, ${size(bytes)}")

    companion object {
        fun decode(text: String?): AutoCleanResult? {
            val f = text?.split('|', limit = 5) ?: return null
            if (f.size < 5) return null
            return AutoCleanResult(
                timeMs = f[0].toLongOrNull() ?: return null,
                files = f[1].toIntOrNull() ?: return null,
                bytes = f[2].toLongOrNull() ?: return null,
                failed = f[3].toIntOrNull() ?: return null,
                error = f[4].takeIf { it.isNotEmpty() },
            )
        }
    }
}
