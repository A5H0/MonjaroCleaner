package app.mcleaner.core.junk

import app.mcleaner.core.policy.PackageNames
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtectedCacheTest {
    @Test
    fun `the car launcher keeps its icon layout base in the cache folder`() {
        assertTrue(ProtectedCache.covers("ecarx.launcher3"))
        assertEquals(listOf("shortCut*"), ProtectedCache.patternsFor("ecarx.launcher3"))
        assertTrue(ProtectedCache.of("ecarx.launcher3")!!.what.isNotBlank())
    }

    @Test
    fun `clearing every app's cache at once warns about the launcher's layout`() {
        assertEquals(
            "Сбросятся и настройки, которые приложения хранят в кэше: у лаунчера магнитолы — расположение иконок в окне всех приложений.",
            ProtectedCache.lostOnFullClear(),
        )
    }

    @Test
    fun `other apps keep nothing`() {
        assertFalse(ProtectedCache.covers("com.example.game"))
        assertEquals(emptyList<String>(), ProtectedCache.patternsFor("com.example.game"))
    }

    @Test
    fun `the kept names match the base with its journal files and nothing else`() {
        listOf("shortCut", "shortCut-wal", "shortCut-shm", "shortCut-journal").forEach {
            assertTrue(it, ProtectedCache.keeps("ecarx.launcher3", it))
        }
        listOf("icons", "shortcut", "a_shortCut", "image_cache").forEach {
            assertFalse(it, ProtectedCache.keeps("ecarx.launcher3", it))
        }
        assertFalse(ProtectedCache.keeps("com.example.game", "shortCut"))
    }

    @Test
    fun `every entry is a valid package and a plain file name pattern`() {
        // The patterns go to `find -name` as root: no paths, no quotes.
        ProtectedCache.ENTRIES.forEach { e ->
            assertTrue(e.pkg, PackageNames.isValid(e.pkg))
            assertTrue(e.pkg, e.files.isNotEmpty())
            e.files.forEach { assertTrue(it, Regex("""[A-Za-z0-9._*?-]+""").matches(it) && it != "*") }
        }
    }
}
