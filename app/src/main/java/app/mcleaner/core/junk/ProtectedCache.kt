package app.mcleaner.core.junk

import app.mcleaner.core.i18n.tr

/**
 * Apps that keep settings in their cache folders, where they do not belong: the external one,
 * `Android/data/<pkg>/cache`, and the internal one, `/data/user/<userId>/<pkg>/cache`. MCleaner never offers
 * such a folder as junk and clears it file by file, leaving the listed files: nothing is deleted and put back.
 * The system's own clearing cannot spare them: deleteCache is not used for these apps, and around
 * `pm trim-caches` the files are copied aside and put back (CacheCleaner.trimAll).
 *
 * To add an app: one [Entry] with its package, the file name patterns to keep (`find -name` globs, matched at
 * any depth of the cache folder) and what the user would lose.
 */
object ProtectedCache {
    /**
     * [files]: kept in the external cache; [internal]: kept in the internal cache, which only root reaches.
     * [what]: what the user would lose, in the nominative; [whose]: the app in the genitive, for «у …».
     */
    data class Entry(
        val pkg: String,
        val files: List<String>,
        val what: String,
        val whatEn: String,
        val whose: String,
        val whoseEn: String,
        val internal: List<String> = emptyList(),
    )

    val ENTRIES: List<Entry> = listOf(
        // The all-apps window, «4 квадратика». Clearing the cache on 2026-12-06 (junk) and 2026-12-23 («Очистить
        // кэш» in «Приложения») reset the order of its icons. The launcher reads that order from cacheUtils/cdu_pa_*
        // in its internal cache, one file per icon with its page, column and row (seen on the car 2026-12-24:
        // «launcher3-cache: read: AppPaneSortModel»). The external SQLite base `shortCut` (+ -wal, -shm) is kept too.
        Entry(
            "ecarx.launcher3", listOf("shortCut*"),
            what = "расположение иконок в окне всех приложений", whatEn = "the order of icons in the all-apps window",
            whose = "лаунчера магнитолы", whoseEn = "the head unit's launcher",
            internal = listOf("cdu_*"),
        ),
    )

    /** For the system's whole-cache clear, which spares nothing: the kept files are copied aside and put back. */
    fun keptOnFullClear(): String = tr(
        "Настройки, которые приложения хранят в кэше, MCleaner сохранит до очистки и вернёт после: " +
            ENTRIES.joinToString("; ") { "у ${it.whose} — ${it.what}" } + ". Если сохранить не получится, кэш очищен не будет.",
        "Settings that apps keep in their cache are saved before and put back after: " +
            ENTRIES.joinToString("; ") { "${it.whoseEn}: ${it.whatEn}" } + ". If they cannot be saved, nothing is cleared.",
    )

    private val byPkg = ENTRIES.associateBy { it.pkg }

    fun of(pkg: String): Entry? = byPkg[pkg]

    fun covers(pkg: String): Boolean = pkg in byPkg

    fun patternsFor(pkg: String): List<String> = byPkg[pkg]?.files.orEmpty()

    fun internalFor(pkg: String): List<String> = byPkg[pkg]?.internal.orEmpty()

    /** Whether a file of this name in the app's cache is kept (same meaning as `find -name`). */
    fun keeps(pkg: String, fileName: String): Boolean = patternsFor(pkg).any { glob(it).matches(fileName) }

    private fun glob(pattern: String): Regex =
        Regex(pattern.split('*').joinToString(".*") { part -> part.split('?').joinToString(".") { Regex.escape(it) } })
}
