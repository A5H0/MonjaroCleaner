package app.mcleaner.core.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ShownIconsTest {
    private fun live(vararg titles: String) = titles.withIndex().associate { (i, t) -> Cdu.fileName(t) to PaneItem(t, 1, i % 6, i / 6) }

    private fun row(title: String, id: Long, kept: Int = 1) = BaseTitle(title, id, kept, kept)

    private val none: (String) -> Boolean = { false }

    @Test
    fun `a file the launcher wrote no row for is not shown`() {
        val r = ShownIcons.find(live("A", "B", "C", "Old"), listOf(row("A", 101), row("B", 102), row("C", 103), row("Old", 50, kept = 0)), emptyMap(), none)
        assertEquals(setOf(Cdu.fileName("Old")), r.hidden)
        assertEquals(emptyList<String>(), r.unknown)
    }

    @Test
    fun `without the base, or when most would go, nothing is hidden`() {
        assertTrue(ShownIcons.find(live("A", "B"), emptyList(), emptyMap(), none).hidden.isEmpty())
        assertTrue(ShownIcons.find(live("A", "B", "C"), listOf(row("A", 1)), emptyMap(), none).hidden.isEmpty())
    }

    @Test
    fun `a row of the last openings counts as shown`() {
        // A drag gave C a row of its own, and the rows before it look like an older copy.
        val r = ShownIcons.find(live("A", "B", "C"), listOf(row("A", 101, kept = 0), row("B", 102), row("C", 104)), emptyMap(), none)
        assertTrue(r.hidden.isEmpty())
    }

    @Test
    fun `a title changed with the language is found by the file's name, one found nowhere stops the hiding`() {
        val files = mapOf(Cdu.fileName("Phone") to PaneItem("Телефон", 1, 0, 0)) + live("A", "B", "Old")
        assertEquals(setOf(Cdu.fileName("Old")), ShownIcons.find(files, listOf(row("Phone", 101), row("A", 102), row("B", 103)), emptyMap(), none).hidden)
        val odd = ShownIcons.find(live("A", "B", "Old"), listOf(row("A", 101), row("B", 102), row("New name", 103)), mapOf("New name" to "p/c"), none)
        assertTrue(odd.hidden.isEmpty())
        assertEquals(listOf("New name"), odd.unknown)
        // Unless its app is gone.
        assertEquals(1, ShownIcons.find(live("A", "B", "Old"), listOf(row("A", 101), row("B", 102), row("New name", 103)), mapOf("New name" to "p/c")) { it == "p/c" }.hidden.size)
    }

    @Test
    fun `hidden files go to free cells after the last icon, then to the gaps from the end`() {
        val g = PaneGrid(3, 1, listOf(1, 2), listOf("a", null, "b", "c", null, null))
        assertEquals(
            mapOf("h1" to Place(2, 1, 0), "h2" to Place(2, 2, 0), "h3" to Place(1, 1, 0)),
            ShownIcons.aside(g, setOf("h3", "h1", "h2", "h4")),
        )
    }

    @Test
    fun `an icon outside its page does not fit`() {
        assertTrue(PaneGrid.fits(PaneItem("A", 1, 5, 1)))
        for (i in listOf(PaneItem("A", 1, 6, 0), PaneItem("A", 1, 0, 2), PaneItem("A", 1, -1, 0), PaneItem("A", 1, 5, 0, spanX = 2))) assertTrue(!PaneGrid.fits(i))
    }
}
