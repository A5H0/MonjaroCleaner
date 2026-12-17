package app.mcleaner.core.i18n

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

class LangTest {
    @After
    fun reset() {
        Lang.current = Language.RU
    }

    @Test
    fun `russian by default, english when chosen`() {
        assertEquals("Обзор", tr("Обзор", "Overview"))
        Lang.current = Language.EN
        assertEquals("Overview", tr("Обзор", "Overview"))
    }

    @Test
    fun `russian plural forms`() {
        fun f(n: Long) = ruPlural(n, "ускорение", "ускорения", "ускорений")
        assertEquals("ускорение", f(1))
        assertEquals("ускорения", f(3))
        assertEquals("ускорений", f(5))
        assertEquals("ускорений", f(11))
        assertEquals("ускорений", f(14))
        assertEquals("ускорение", f(21))
        assertEquals("ускорения", f(22))
        assertEquals("ускорений", f(0))
        assertEquals("1 ускорение", count(1, "ускорение", "ускорения", "ускорений", "boost", "boosts"))
        Lang.current = Language.EN
        assertEquals("2 boosts", count(2, "ускорение", "ускорения", "ускорений", "boost", "boosts"))
    }

    @Test
    fun `arabic by the english text, templates and fallback`() {
        Lang.current = Language.AR
        assertEquals("نظرة عامة", tr("Обзор", "Overview"))
        assertEquals("متاح 1.2 GB · 45%", tr("Свободно 1,2 ГБ · 45%", "Free 1.2 GB · 45%"))
        assertEquals("2 تسريعات", count(2, "ускорение", "ускорения", "ускорений", "boost", "boosts"))
        assertEquals("Not in the table", tr("Нет в таблице", "Not in the table"))
        assertEquals("12 ث", tr("12 с", "12 s"))
        assertEquals("Shizuku s", tr("Shizuku с", "Shizuku s"))
    }

    @Test
    fun systemLanguageDecidesTheDefault() {
        assertEquals(Language.RU, Lang.forSystem("ru"))
        assertEquals(Language.AR, Lang.forSystem("ar"))
        assertEquals(Language.EN, Lang.forSystem("en"))
        assertEquals(Language.EN, Lang.forSystem("de"))
        assertEquals(Language.EN, Lang.forSystem(null))
    }
}
