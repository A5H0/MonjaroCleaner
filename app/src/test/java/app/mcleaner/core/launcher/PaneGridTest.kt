package app.mcleaner.core.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PaneGridTest {
    /** A grid of [cols]×[rows] per page from a picture: one letter per item, `.` for an empty cell, `|` between pages. */
    private fun grid(picture: String, cols: Int = 3, rows: Int = 1, screens: List<Long>? = null): PaneGrid {
        val pages = picture.split('|')
        val ids = screens ?: pages.indices.map { it + 1L }
        return PaneGrid(cols, rows, ids, pages.flatMap { p -> p.map { c -> if (c == '.') null else c.toString() } })
    }

    private fun PaneGrid.picture(): String =
        slots.chunked(perPage).joinToString("|") { page -> page.joinToString("") { it ?: "." } }

    @Test
    fun `dropping on an empty cell just moves the icon`() {
        assertEquals(".BC|.A.", grid("ABC|...").move("A", 4).picture())
    }

    @Test
    fun `dropping on an icon puts it there and shifts the rest towards the nearest empty cell`() {
        // The nearest empty cell is before: B steps back.
        assertEquals("ABD|C..", grid("A.B|CD.").move("D", 2).picture())
        assertEquals("ADB|C..", grid("A.B|CD.").move("D", 1).picture())
        // Only after: A and B step forward.
        assertEquals("DAB|C..", grid("AB.|CD.").move("D", 0).picture())
        // As near before as after: forward.
        assertEquals(".DA|...", grid(".A.|D..").move("D", 1).picture())
    }

    @Test
    fun `on a full page the icons spill over to the next page, which the car launcher cannot do`() {
        // Page 1 is full: dropping F on B pushes C onto page 2.
        assertEquals("AFB|CDE|...", grid("ABC|DE.|F..").move("F", 1).picture())
        assertEquals("FAB|CDE|...", grid("ABC|DE.|..F").move("F", 0).picture())
    }

    @Test
    fun `moving forward on a full page closes the gap behind instead of pushing everything on`() {
        // A goes to the end of its page: B and C step back into its place, page 2 stays as it was.
        assertEquals("BCA|DEF|G..", grid("ABC|DEF|G..").move("A", 2).picture())
    }

    @Test
    fun `when the nearest gap is far ahead the icons go forward across pages`() {
        // From page 1 to the start of full page 3: the gap left on page 1 is farther than page 4's first cell.
        val g = grid("ABC|DEF|GHI|...", cols = 3, rows = 1)
        assertEquals(".BC|DEF|AGH|I..", g.move("A", 6).picture())
    }

    @Test
    fun `a move nowhere changes nothing`() {
        val g = grid("ABC|...")
        assertEquals(g, g.move("A", 0))
        assertEquals(g, g.move("Z", 1))
        assertEquals(g, g.move("A", 99))
        assertEquals(g, g.move("A", -1))
    }

    @Test
    fun `slots are counted page by page, row by row`() {
        val g = PaneGrid(6, 2, listOf(1, 2, 5, 6), List(48) { null })
        assertEquals(12, g.perPage)
        assertEquals(Place(1, 0, 0), g.placeOf(0))
        assertEquals(Place(1, 5, 0), g.placeOf(5))
        assertEquals(Place(1, 0, 1), g.placeOf(6))
        assertEquals(Place(2, 0, 0), g.placeOf(12))
        assertEquals(Place(6, 5, 1), g.placeOf(47))
        assertEquals(13, g.indexOf(Place(2, 1, 0)))
        assertNull(g.indexOf(Place(3, 0, 0)))
        assertNull(g.indexOf(Place(1, 6, 0)))
        assertNull(g.indexOf(Place(1, 0, 2)))
    }

    @Test
    fun `the grid is built from the files, pages in the launcher's order`() {
        val items = mapOf(
            "a" to PaneItem("A", 5, 0, 0),
            "b" to PaneItem("B", 1, 1, 0),
            "c" to PaneItem("C", 2, 0, 1),
        )
        val g = PaneGrid.of(items, screenOrder = listOf(1, 2, 5), cols = 2, rows = 2)
        assertEquals(listOf(1L, 2L, 5L), g.screens)
        assertEquals(listOf(null, "b", null, null, null, null, "c", null, "a", null, null, null), g.slots)
        assertFalse(g.inventedPages)
    }

    @Test
    fun `without the launcher's page order the pages go by number`() {
        val items = mapOf("a" to PaneItem("A", 6, 0, 0), "b" to PaneItem("B", 1, 0, 0))
        assertEquals(listOf(1L, 6L), PaneGrid.of(items, emptyList(), cols = 1, rows = 1).screens)
        // A page the order does not know goes after the known ones.
        assertEquals(listOf(6L, 1L), PaneGrid.of(items, listOf(6), cols = 1, rows = 1).screens)
    }

    @Test
    fun `two icons on one cell or one outside the grid go to the next free cell`() {
        // On the car Shizuku's leftover file sat on P.BT's cell.
        val items = mapOf(
            "pbt" to PaneItem("P.BT", 1, 1, 0),
            "shizuku" to PaneItem("Shizuku", 1, 1, 0),
            "wide" to PaneItem("Wide", 1, 9, 0),
            "low" to PaneItem("Low", 1, 0, 5),
        )
        val g = PaneGrid.of(items, listOf(1), cols = 3, rows = 2)
        assertEquals("pbt", g.slots[1])
        assertEquals("shizuku", g.slots[2])
        // The rest fill the free cells in order of their key.
        assertEquals(setOf("low", "wide"), setOf(g.slots[0], g.slots[3]))
        assertEquals(4, g.slots.count { it != null })
    }

    @Test
    fun `more icons than cells get a page of their own, and such a grid is marked`() {
        val items = mapOf("a" to PaneItem("A", 1, 0, 0), "b" to PaneItem("B", 1, 0, 0))
        val g = PaneGrid.of(items, listOf(1), cols = 1, rows = 1)
        assertEquals(listOf(1L, 2L), g.screens)
        assertTrue(g.inventedPages)
        assertEquals(listOf("a", "b"), g.slots)
    }

    @Test
    fun `sorting packs the icons from the first cell`() {
        assertEquals("DBA|C..", grid("A.B|C.D").arrange { listOf("D", "B", "A", "C") }.picture())
        assertEquals("ABC|D..", grid("A.B|C.D").arrange { it }.picture())
    }

    @Test
    fun `the first page can stay as it is, gaps too`() {
        assertEquals("A.B|DC.", grid("A.B|C.D").arrange(keepFirstPage = true) { it.reversed() }.picture())
        // One page alone: nothing to sort.
        assertEquals("A.B", grid("A.B").arrange(keepFirstPage = true) { it.reversed() }.picture())
    }

    @Test
    fun `places are what the files get`() {
        val g = grid("A.B|C..", cols = 3, rows = 1, screens = listOf(1, 5))
        assertEquals(mapOf("A" to Place(1, 0, 0), "B" to Place(1, 2, 0), "C" to Place(5, 0, 0)), g.places())
    }
}
