package app.mcleaner.core.cpu

import org.junit.Assert.assertEquals
import org.junit.Test

class CoreColumnsTest {
    @Test
    fun `up to four cores one under another, more in two columns`() {
        assertEquals(listOf(listOf(0, 1)), CoreColumns.of(2))
        assertEquals(listOf(listOf(0, 1, 2, 3)), CoreColumns.of(4))
        assertEquals(listOf(listOf(0, 1, 2), listOf(3, 4, 5)), CoreColumns.of(6))
        assertEquals(listOf(listOf(0, 1, 2, 3), listOf(4, 5, 6, 7)), CoreColumns.of(8))
        assertEquals(listOf(listOf(0, 1, 2), listOf(3, 4)), CoreColumns.of(5))
    }
}
