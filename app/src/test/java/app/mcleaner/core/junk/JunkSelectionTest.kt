package app.mcleaner.core.junk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class JunkSelectionTest {
    private val log1 = JunkItem("/s/a.log", 100, JunkCategory.LOGS)
    private val log2 = JunkItem("/s/b.log", 200, JunkCategory.LOGS)
    private val apk = JunkItem("/s/x.apk", 5000, JunkCategory.APK)
    private val tmp = JunkItem("/s/c.tmp", 10, JunkCategory.TEMP)
    private val junk = listOf(log1, log2, apk, tmp).groupBy { it.category }

    @Test
    fun `initial selection takes everything except APK`() {
        val s = JunkSelection.initial(junk)
        assertEquals(setOf(log1.path, log2.path, tmp.path), s)
        assertEquals(CategoryState.NONE, JunkSelection.state(JunkCategory.APK, junk, s))
        assertEquals(CategoryState.ALL, JunkSelection.state(JunkCategory.LOGS, junk, s))
    }

    @Test
    fun `leftovers are preselected except whitelisted ones, kept data is not`() {
        val left = JunkItem("/s/Android/data/com.removed.app", 9000, JunkCategory.LEFTOVERS)
        val navi = JunkItem("/s/Android/data/ru.yandex.yandexnavi", 500, JunkCategory.LEFTOVERS, whitelisted = true)
        val kept = JunkItem("/s/Android/data/com.android.chrome", 100, JunkCategory.KEPT_DATA)
        val junk = listOf(log1, left, navi, kept).groupBy { it.category }
        val s = JunkSelection.initial(junk)
        assertEquals(setOf(log1.path, left.path), s)
        // The category checkbox is ALL with every non-whitelisted folder picked, and never touches the whitelisted one.
        assertEquals(CategoryState.ALL, JunkSelection.state(JunkCategory.LEFTOVERS, junk, s))
        val cleared = JunkSelection.toggleCategory(s, JunkCategory.LEFTOVERS, junk)
        assertEquals(setOf(log1.path), cleared)
        assertEquals(setOf(log1.path, left.path), JunkSelection.toggleCategory(cleared, JunkCategory.LEFTOVERS, junk))
        // One by one the user may still pick it.
        assertTrue(navi.path in JunkSelection.toggleItem(s, navi.path))
    }

    @Test
    fun `kept data is not preselected`() {
        val left = JunkItem("/s/Android/data/com.removed.app", 9000, JunkCategory.LEFTOVERS)
        val kept = JunkItem("/s/Android/data/com.android.chrome", 100, JunkCategory.KEPT_DATA)
        val withLeft = (listOf(log1, left, kept)).groupBy { it.category }
        assertEquals(setOf(log1.path, left.path), JunkSelection.initial(withLeft))
        assertEquals(
            "Удалить 2 папки со всем содержимым, 1 КБ? Это нельзя отменить.",
            JunkSelection.deletePrompt(listOf(left, kept), "1 КБ"),
        )
    }

    @Test
    fun `delete prompt says folders go with everything inside`() {
        app.mcleaner.core.i18n.Lang.current = app.mcleaner.core.i18n.Language.RU
        val left = JunkItem("/s/Android/data/com.removed.app", 9000, JunkCategory.LEFTOVERS)
        assertEquals("Удалить 2 файла, 4 МБ? Это нельзя отменить.", JunkSelection.deletePrompt(listOf(log1, log2), "4 МБ"))
        assertEquals(
            "Удалить 1 папку со всем содержимым и 1 файл, 4 МБ? Это нельзя отменить.",
            JunkSelection.deletePrompt(listOf(left, log1), "4 МБ"),
        )
        assertEquals("Удалить 1 папку со всем содержимым, 4 МБ? Это нельзя отменить.", JunkSelection.deletePrompt(listOf(left), "4 МБ"))
    }

    @Test
    fun `toggling one file makes the category partial`() {
        val s = JunkSelection.toggleItem(JunkSelection.initial(junk), log1.path)
        assertEquals(CategoryState.SOME, JunkSelection.state(JunkCategory.LOGS, junk, s))
        assertEquals(listOf(log2, tmp), JunkSelection.selectedItems(junk, s))
        assertEquals(210L, JunkSelection.selectedBytes(junk, s))
    }

    @Test
    fun `toggling a partial or empty category selects all its files, a full one clears it`() {
        var s = JunkSelection.toggleItem(JunkSelection.initial(junk), log1.path)
        s = JunkSelection.toggleCategory(s, JunkCategory.LOGS, junk)
        assertEquals(CategoryState.ALL, JunkSelection.state(JunkCategory.LOGS, junk, s))
        s = JunkSelection.toggleCategory(s, JunkCategory.LOGS, junk)
        assertEquals(CategoryState.NONE, JunkSelection.state(JunkCategory.LOGS, junk, s))
        s = JunkSelection.toggleCategory(s, JunkCategory.APK, junk)
        assertEquals(setOf(tmp.path, apk.path), s)
    }

    @Test
    fun `after rescan only still-existing paths stay selected`() {
        val s = JunkSelection.initial(junk)
        val rescanned = listOf(log2, apk).groupBy { it.category }
        assertEquals(setOf(log2.path), JunkSelection.retain(s, rescanned))
    }

    @Test
    fun `trash and system logs wait for the user, ad folders are selected`() {
        fun one(c: JunkCategory) = c to listOf(JunkItem("/s/${c.name}", 1, c))
        val junk = mapOf(one(JunkCategory.TRASH), one(JunkCategory.SYSTEM_LOGS), one(JunkCategory.NET_CAPTURES), one(JunkCategory.ADS))
        assertEquals(setOf("/s/ADS"), JunkSelection.initial(junk))
    }
}
