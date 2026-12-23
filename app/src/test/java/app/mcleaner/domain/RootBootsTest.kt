package app.mcleaner.domain

import org.junit.Assert.assertEquals
import org.junit.Test

class RootBootsTest {
    private val saved = HashMap<String, Set<String>>()
    private val sets = object : StringSets {
        override fun get(key: String) = saved[key].orEmpty()
        override fun set(key: String, value: Set<String>) { saved[key] = value }
    }
    private var bootId: String? = "76cf5d48\n"
    private val boots = RootBoots(sets) { bootId }

    /** The car, 23.12: the system hung and Android started anew. BOOT_COUNT grew, but the unit, its kernel and the root daemon went on. */
    @Test
    fun `Android starting anew is not a restart of the unit`() {
        boots.mark()
        boots.mark()
        assertEquals(1, boots.count)
    }

    @Test
    fun `a restart of the unit counts`() {
        boots.mark()
        bootId = "0a1b2c3d\n"
        boots.mark()
        assertEquals(2, boots.count)
    }

    @Test
    fun `an unreadable boot id proves nothing`() {
        bootId = null
        boots.mark()
        bootId = " \n"
        boots.mark()
        assertEquals(0, boots.count)
    }

    /** 1.16 builds before this one saved BOOT_COUNT numbers there. */
    @Test
    fun `what was counted the old way is not trusted`() {
        saved["root_boots"] = setOf("4975", "4976")
        assertEquals(0, boots.count)
    }

    @Test
    fun `turned off, it has to be shown again`() {
        boots.mark()
        boots.forget()
        assertEquals(0, boots.count)
    }
}
