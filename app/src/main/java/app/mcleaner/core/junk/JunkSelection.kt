package app.mcleaner.core.junk

import app.mcleaner.core.i18n.count
import app.mcleaner.core.i18n.tr

enum class CategoryState { ALL, SOME, NONE }

/** Selection of junk files by path; categories are just a way to (de)select many at once. */
object JunkSelection {
    /** Installers, trash, system logs and apps removed with their data kept (they may come back) are picked by the user. */
    private val NOT_PRESELECTED = setOf(
        JunkCategory.APK, JunkCategory.TRASH, JunkCategory.SYSTEM_LOGS, JunkCategory.NET_CAPTURES, JunkCategory.KEPT_DATA,
    )

    /** Everything except [NOT_PRESELECTED] and whitelisted apps' folders: those the user picks. */
    fun initial(junk: Map<JunkCategory, List<JunkItem>>): Set<String> =
        junk.filterKeys { it !in NOT_PRESELECTED }.values.flatten().filter { !it.whitelisted }.mapTo(mutableSetOf()) { it.path }

    fun state(category: JunkCategory, junk: Map<JunkCategory, List<JunkItem>>, selected: Set<String>): CategoryState {
        // Whitelisted folders are picked one by one, so they do not decide the state of the category.
        val items = junk[category].orEmpty().filter { !it.whitelisted }.ifEmpty { junk[category].orEmpty() }
        val n = items.count { it.path in selected }
        return when {
            n == 0 -> CategoryState.NONE
            n == items.size -> CategoryState.ALL
            else -> CategoryState.SOME
        }
    }

    fun toggleItem(selected: Set<String>, path: String): Set<String> =
        if (path in selected) selected - path else selected + path

    /** Full category → clear it; partial or empty → select all its files. */
    fun toggleCategory(selected: Set<String>, category: JunkCategory, junk: Map<JunkCategory, List<JunkItem>>): Set<String> {
        val paths = junk[category].orEmpty().filter { !it.whitelisted }.map { it.path }
            .ifEmpty { junk[category].orEmpty().map { it.path } }
        return if (state(category, junk, selected) == CategoryState.ALL) selected - paths.toSet() else selected + paths
    }

    fun selectedItems(junk: Map<JunkCategory, List<JunkItem>>, selected: Set<String>): List<JunkItem> =
        JunkCategory.entries.flatMap { junk[it].orEmpty() }.filter { it.path in selected }

    fun selectedBytes(junk: Map<JunkCategory, List<JunkItem>>, selected: Set<String>): Long =
        selectedItems(junk, selected).sumOf { it.sizeBytes }

    /** Confirmation text: a removed app's folder goes with everything inside, so it is named as a folder. */
    fun deletePrompt(items: List<JunkItem>, size: String): String {
        val folders = items.count { it.category == JunkCategory.LEFTOVERS || it.category == JunkCategory.KEPT_DATA }
        val files = items.size - folders
        val what = listOfNotNull(
            if (folders > 0) count(folders, "папку", "папки", "папок", "folder", "folders") + tr(" со всем содержимым", " with everything inside") else null,
            if (files > 0 || folders == 0) count(files, "файл", "файла", "файлов", "file", "files") else null,
        ).joinToString(tr(" и ", " and "))
        return tr("Удалить $what, $size? Это нельзя отменить.", "Delete $what, $size? This cannot be undone.")
    }

    fun retain(selected: Set<String>, junk: Map<JunkCategory, List<JunkItem>>): Set<String> =
        selected intersect junk.values.flatten().mapTo(mutableSetOf()) { it.path }
}
