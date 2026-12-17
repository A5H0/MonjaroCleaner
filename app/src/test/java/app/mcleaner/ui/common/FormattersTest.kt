package app.mcleaner.ui.common

import org.junit.Assert.assertEquals
import org.junit.Test

class FormattersTest {
    private val mb = 1024L * 1024
    private val gb = 1024L * mb

    @Test
    fun megabytes_integer() {
        assertEquals("612 МБ", Formatters.bytes(612 * mb))
        assertEquals("0 МБ", Formatters.kb(0))
        assertEquals("1 МБ", Formatters.bytes(700 * 1024L))
    }

    @Test
    fun gigabytes_oneDecimalComma() {
        assertEquals("1,2 ГБ", Formatters.bytes(1288490188L))
        assertEquals("8 ГБ", Formatters.bytes(8 * gb))
    }

    @Test
    fun usedOfTotal() {
        assertEquals("5,1 / 8 ГБ", Formatters.usedOfTotal(5_476_083_302L, 8 * gb))
    }

    @Test
    fun size_kilobytesBelowOneMegabyte() {
        assertEquals("0 КБ", Formatters.size(0))
        assertEquals("1 КБ", Formatters.size(3))
        assertEquals("2 КБ", Formatters.size(1025))
        assertEquals("1023 КБ", Formatters.size(mb - 1024))
        assertEquals("1 МБ", Formatters.size(mb))
        assertEquals("1,5 ГБ", Formatters.size(gb + gb / 2))
        assertEquals("0 КБ", Formatters.size(-1))
    }

    @Test
    fun share_percentOfWhole() {
        assertEquals("25%", Formatters.share(25, 100))
        assertEquals("2,5%", Formatters.share(25, 1000))
        assertEquals("<0,1%", Formatters.share(1, 10_000))
        assertEquals("0%", Formatters.share(0, 100))
        assertEquals("0%", Formatters.share(5, 0))
        assertEquals("100%", Formatters.share(200, 100))
    }

    @Test
    fun negative_clampedToZero() {
        assertEquals("0 МБ", Formatters.bytes(-5))
    }

    @Test
    fun dateTime_isDayMonthYear() {
        val utc = java.util.TimeZone.getTimeZone("UTC")
        // 7 Dec 2026, 14:46 UTC
        assertEquals("07/12/26 14:46", Formatters.dateTime(1796654760000L, utc))
    }

    @Test
    fun systemDate_rewritesIsoStamp_keepsOtherText() {
        assertEquals("25/11/26 15:54", Formatters.systemDate("2026-11-25 15:54:19"))
        assertEquals("никогда", Formatters.systemDate("никогда"))
    }
}
