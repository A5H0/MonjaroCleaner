package app.mcleaner.core.launcher

/**
 * Icons that have a file but that the launcher does not show: old names of an app (another language), apps the
 * firmware hides. Every start of the window adds a row to the base for each icon it shows, so a file without such a
 * row only took a cell in the editor, which stayed empty in the car.
 */
object ShownIcons {
    /** [hidden]: file names. [unknown]: titles the launcher shows that no file answers to; with any of them nothing is hidden. */
    data class Result(val hidden: Set<String>, val unknown: List<String>)

    /**
     * [live]: the files of the editor. [titles]: the base's. [gone]: whether the app of a base title (`pkg/cls`) is
     * not installed any more. In doubt an icon counts as shown.
     */
    fun find(live: Map<String, PaneItem>, titles: List<BaseTitle>, components: Map<String, String?>, gone: (String) -> Boolean): Result {
        val newest = titles.filter { it.kept > 0 }
        if (newest.isEmpty()) return Result(emptySet(), emptyList())
        val fileTitles = live.values.map { it.title }.toSet()
        // A file keeps its name when the title changes with the language: either may be the base's.
        val unknown = newest.map { it.title }
            .filter { it !in fileTitles && Cdu.fileName(it) !in live && components[it]?.let(gone) != true }
        // A row not older than two openings still counts: icons moved by hand can make their own rows.
        val recent = titles.maxOf { it.newestId } - 2L * live.size
        val shown = titles.filter { it.kept > 0 || it.newestId > recent }
        val shownTitles = shown.map { it.title }.toSet()
        val shownNames = shown.map { Cdu.fileName(it.title) }.toSet()
        val hidden = live.filter { (name, item) -> item.title !in shownTitles && name !in shownNames }.keys
        val sure = unknown.isEmpty() && hidden.size * 2 < live.size
        return Result(if (sure) hidden else emptySet(), unknown)
    }

    /**
     * Where the files of [hidden] icons go when an order is written: free cells after the last icon, so that they never
     * share a cell with an icon that is shown. Those that find no cell stay where they are.
     */
    fun aside(grid: PaneGrid, hidden: Set<String>): Map<String, Place> {
        val last = grid.slots.indexOfLast { it != null }
        val free = grid.slots.indices.filter { grid.slots[it] == null }
        val cells = free.filter { it > last } + free.filter { it < last }.reversed()
        return hidden.sorted().zip(cells).associate { (name, at) -> name to grid.placeOf(at) }
    }
}
