package app.mcleaner.core.launcher

/** A cell of the all-apps window: page ([screenId]), column, row. */
data class Place(val screenId: Long, val cellX: Int, val cellY: Int)

/**
 * The all-apps window as one row of cells: page after page ([screens], in the launcher's order), on each page row
 * after row. [slots] holds an item key or null for an empty cell. Pure: every change returns a new grid.
 * [inventedPages]: more icons than cells, so pages were added that the launcher does not have.
 */
data class PaneGrid(
    val cols: Int,
    val rows: Int,
    val screens: List<Long>,
    val slots: List<String?>,
    val inventedPages: Boolean = false,
) {
    val perPage: Int get() = cols * rows

    fun placeOf(index: Int): Place {
        val inPage = index % perPage
        return Place(screens[index / perPage], inPage % cols, inPage / cols)
    }

    fun indexOf(place: Place): Int? {
        val page = screens.indexOf(place.screenId)
        if (page < 0 || place.cellX !in 0 until cols || place.cellY !in 0 until rows) return null
        return page * perPage + place.cellY * cols + place.cellX
    }

    fun places(): Map<String, Place> = slots.withIndex().mapNotNull { (i, k) -> k?.let { it to placeOf(i) } }.toMap()

    /**
     * Puts [key] on cell [to]. If an icon is there, the icons from [to] up to the nearest empty cell (the one [key]
     * left counts) shift one step towards it, across pages if need be; on a tie forward, onto the next page. So a
     * full page takes a new icon, which the car launcher itself refuses.
     */
    fun move(key: String, to: Int): PaneGrid {
        val from = slots.indexOf(key)
        if (from < 0 || to !in slots.indices || from == to) return this
        val s = slots.toMutableList()
        s[from] = null
        if (s[to] != null) {
            val ahead = (to + 1 until s.size).firstOrNull { s[it] == null }
            val behind = (to - 1 downTo 0).firstOrNull { s[it] == null }
            if (ahead != null && (behind == null || ahead - to <= to - behind)) {
                for (i in ahead downTo to + 1) s[i] = s[i - 1]
            } else if (behind != null) {
                for (i in behind until to) s[i] = s[i + 1]
            }
        }
        s[to] = key
        return copy(slots = s)
    }

    /**
     * The icons packed from the first cell in the order [sort] gives them. [keepFirstPage]: the first page stays as it
     * is, gaps included, and the rest is packed from the second; its free cells are taken only when nothing else is.
     */
    fun arrange(keepFirstPage: Boolean = false, sort: (List<String>) -> List<String>): PaneGrid {
        val from = if (keepFirstPage) minOf(perPage, slots.size) else 0
        val s = slots.take(from).toMutableList()
        val rest = sort(slots.drop(from).filterNotNull())
        repeat(slots.size - from) { s += rest.getOrNull(it) }
        for (k in rest.drop(slots.size - from)) s[s.indexOf(null)] = k
        return copy(slots = s)
    }

    companion object {
        const val COLS = 6
        const val ROWS = 2

        /** Whether the icon lies on its page whole. */
        fun fits(item: PaneItem): Boolean = item.cellX >= 0 && item.cellY >= 0 &&
            item.cellX + item.spanX.coerceAtLeast(1) <= COLS && item.cellY + item.spanY.coerceAtLeast(1) <= ROWS

        /**
         * The grid the launcher shows for these files ([items] by key). Pages go in [screenOrder] (the launcher's
         * workspaceScreens by rank), pages it does not list after, by number. An icon on a taken cell or outside the
         * grid goes to the next free cell (from the start if none is after it).
         */
        fun of(items: Map<String, PaneItem>, screenOrder: List<Long>, cols: Int = COLS, rows: Int = ROWS): PaneGrid {
            val screens = (screenOrder + items.values.map { it.screenId }.distinct().sorted()).distinct().toMutableList()
            if (screens.isEmpty()) screens += 1L
            var grid = PaneGrid(cols, rows, screens.toList(), List(screens.size * cols * rows) { null })
            val wanted = items.map { (k, v) -> k to grid.indexOf(Place(v.screenId, v.cellX, v.cellY)) }
            val inGrid = wanted.filter { it.second != null }.sortedWith(compareBy({ it.second }, { it.first }))
            val outside = wanted.filter { it.second == null }.sortedBy { it.first }
            val s = grid.slots.toMutableList()
            var invented = false
            for ((key, at) in inGrid + outside) {
                val start = at ?: 0
                var free = (start until s.size).firstOrNull { s[it] == null } ?: (0 until start).firstOrNull { s[it] == null }
                if (free == null) {
                    screens += (screens.max() + 1)
                    repeat(cols * rows) { s += null }
                    invented = true
                    free = s.indexOfFirst { it == null }
                }
                s[free] = key
            }
            grid = PaneGrid(cols, rows, screens.toList(), s, invented)
            return grid
        }
    }
}
