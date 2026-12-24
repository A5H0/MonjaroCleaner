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
    fun `the car launcher reads the order of icons from cdu files in its internal cache`() {
        // Seen on the car 2026-12-24: «launcher3-cache: read: AppPaneSortModel{title, screenId, cellX, cellY}» comes
        // from /data/data/ecarx.launcher3/cache/cacheUtils/cdu_pa_*, one small file per icon.
        assertEquals(listOf("cdu_*"), ProtectedCache.internalFor("ecarx.launcher3"))
        assertEquals(emptyList<String>(), ProtectedCache.internalFor("com.example.game"))
    }

    @Test
    fun `clearing every app's cache at once says the launcher's layout is saved and put back`() {
        assertEquals(
            "Настройки, которые приложения хранят в кэше, MCleaner сохранит до очистки и вернёт после: " +
                "у лаунчера магнитолы — расположение иконок в окне всех приложений. Если сохранить не получится, кэш очищен не будет.",
            ProtectedCache.keptOnFullClear(),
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
            (e.files + e.internal).forEach { assertTrue(it, Regex("""[A-Za-z0-9._*?-]+""").matches(it) && it != "*") }
        }
    }
}
