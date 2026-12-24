package app.mcleaner.core.launcher

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CduTest {
    private fun hex(s: String): ByteArray = s.replace(" ", "").chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    /** cdu_pa_70685 from the car, 2026-12-24 (`od -An -v -tx1`): GMC on screen 1, column 5, row 1. */
    private val gmc = hex("03000000 47004d00 43000000 01000000 00000000 05000000 01000000 01000000 01000000")

    @Test
    fun `reads a file from the car`() {
        assertEquals(PaneItem("GMC", screenId = 1, cellX = 5, cellY = 1, spanX = 1, spanY = 1), Cdu.decode(gmc))
    }

    @Test
    fun `the file is named after the Java hash of the title it was made with`() {
        assertEquals("cdu_pa_70685", Cdu.fileName("GMC"))
        // The firmware's own apps got their files in English and keep the names: «Телефон» lives in Phone's file.
        assertEquals("cdu_pa_77090126", Cdu.fileName("Phone"))
        assertEquals("cdu_pa_-1039412629", Cdu.fileName("Multimedia"))
        // A no-break space, as in the car's «Яндекс Навигатор».
        assertEquals("cdu_pa_463068868", Cdu.fileName("Яндекс\u00a0Навигатор"))
    }

    @Test
    fun `writes the same bytes it reads`() {
        assertArrayEquals(gmc, Cdu.encode(Cdu.decode(gmc)!!))
        // An odd length pads the string to four bytes: «Телефон» is 7 chars, 16 bytes with the terminator.
        val phone = PaneItem("Телефон", screenId = 1, cellX = 0, cellY = 0)
        val bytes = Cdu.encode(phone)
        assertEquals(4 + 16 + 8 + 16, bytes.size)
        assertEquals(phone, Cdu.decode(bytes))
        val even = PaneItem("Темы", screenId = 1, cellX = 2, cellY = 0)
        assertEquals(4 + 12 + 8 + 16, Cdu.encode(even).size)
        assertEquals(even, Cdu.decode(Cdu.encode(even)))
    }

    @Test
    fun `a new place changes the screen, column and row and nothing else`() {
        val moved = Cdu.withPlace(gmc, screenId = 6, cellX = 2, cellY = 0)!!
        assertEquals(PaneItem("GMC", screenId = 6, cellX = 2, cellY = 0), Cdu.decode(moved))
        assertArrayEquals(gmc.copyOfRange(0, 12), moved.copyOfRange(0, 12))
        assertArrayEquals(gmc.copyOfRange(28, 36), moved.copyOfRange(28, 36))
        // Bytes the format does not explain are kept as they are.
        val longer = gmc + byteArrayOf(9, 8, 7, 6)
        val movedLonger = Cdu.withPlace(longer, 2, 1, 1)!!
        assertArrayEquals(byteArrayOf(9, 8, 7, 6), movedLonger.copyOfRange(36, 40))
        assertEquals(PaneItem("GMC", 2, 1, 1), Cdu.decode(movedLonger))
    }

    @Test
    fun `broken files are not read`() {
        assertNull(Cdu.decode(ByteArray(0)))
        assertNull(Cdu.decode(gmc.copyOf(30)))
        assertNull(Cdu.decode(hex("ffffffff") + ByteArray(32)))
        assertNull(Cdu.decode(hex("00100000") + ByteArray(32)))
        // No terminator after the title.
        val noZero = gmc.copyOf().also { it[10] = 0x41 }
        assertNull(Cdu.decode(noZero))
        assertNull(Cdu.withPlace(gmc.copyOf(20), 1, 1, 1))
    }

    @Test
    fun `reads od output`() {
        val od = " 03 00 00 00 47 00 4d 00 43 00 00 00 01 00 00 00\n 00 00 00 00 05 00 00 00 01 00 00 00 01 00 00 00\n 01 00 00 00\n"
        assertArrayEquals(gmc, Cdu.fromHex(od))
        assertNull(Cdu.fromHex("0g"))
        assertNull(Cdu.fromHex("012"))
    }

    @Test
    fun `bytes become a printf argument with octal escapes`() {
        assertEquals("\\101\\000\\377", Cdu.printfOctal(byteArrayOf(0x41, 0, -1)))
    }
}
