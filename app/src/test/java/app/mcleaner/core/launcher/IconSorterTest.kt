package app.mcleaner.core.launcher

import org.junit.Assert.assertEquals
import org.junit.Test

class IconSorterTest {
    private val facts = mapOf(
        "maps" to SortFacts("Maps", system = false, installedAt = 30),
        "phone" to SortFacts("phone", system = true, installedAt = 1),
        "radio" to SortFacts("راديو", system = true, installedAt = 1),
        "apa" to SortFacts("Apa", system = false, installedAt = 50),
        "odd" to SortFacts("360", system = null, installedAt = 0),
    )
    private val keys = listOf("odd", "radio", "maps", "phone", "apa")
    private val score = mapOf("maps" to 9.0, "phone" to 5.0, "radio" to 7.0, "apa" to 2.0)

    private fun order(s: IconSort, by: Map<String, Double> = score) = IconSorter.order(s, keys, facts, by)

    @Test
    fun orders() {
        assertEquals(listOf("maps", "radio", "phone", "apa", "odd"), order(IconSort.MOST_USED))
        assertEquals(keys, order(IconSort.PACK))
        assertEquals(listOf("odd", "apa", "maps", "phone", "radio"), order(IconSort.ALPHABET))
        assertEquals(listOf("radio", "phone", "maps", "apa", "odd"), order(IconSort.CAR_FIRST))
        assertEquals(listOf("maps", "apa", "radio", "phone", "odd"), order(IconSort.YOURS_FIRST))
        assertEquals(listOf("apa", "maps", "radio", "phone", "odd"), order(IconSort.NEWEST))
    }

    @Test
    fun `every order keeps every icon once`() {
        for (s in IconSort.entries) assertEquals(keys.sorted(), order(s, emptyMap()).sorted())
    }
}
