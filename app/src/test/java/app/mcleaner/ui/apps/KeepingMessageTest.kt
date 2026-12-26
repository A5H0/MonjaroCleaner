package app.mcleaner.ui.apps

import app.mcleaner.core.junk.ProtectedCache
import app.mcleaner.domain.InternalCache
import app.mcleaner.domain.KeepingResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KeepingMessageTest {
    private val launcher = ProtectedCache.of("ecarx.launcher3")!!
    private fun text(r: KeepingResult?, available: Boolean = true) = KeepingMessage.text("Лаунчер", launcher, r, available)

    @Test
    fun `cleared with root - says what was kept`() {
        val t = text(KeepingResult(InternalCache.CLEARED, 3L * 1024 * 1024, kept = 3))
        assertTrue(t, t.startsWith("Лаунчер: кэш очищен (3"))
        assertTrue(t, "расположение иконок в окне всех приложений" in t && "оставлены" in t)
    }

    @Test
    fun `nothing kept - nothing said about it, nothing freed - no size`() {
        assertEquals("Лаунчер: кэш очищен", text(KeepingResult(InternalCache.CLEARED, 0, kept = 0)))
    }

    @Test
    fun `without root - only the external cache, and the system button would reset the layout`() {
        val t = text(KeepingResult(InternalCache.NO_ROOT, 8L * 1024, kept = 2))
        assertTrue(t, t.startsWith("Лаунчер: внешний кэш очищен (8"))
        assertTrue(t, "на этой магнитоле не очистить" in t && "«Очистить кэш»" in t && "сбросит расположение иконок" in t)
    }

    @Test
    fun `partly cleared`() {
        val t = text(KeepingResult(InternalCache.PARTLY, 0, kept = 3))
        assertTrue(t, t.startsWith("Лаунчер: кэш очищен не полностью"))
    }

    @Test
    fun `not done - never suggests the system button`() {
        val failed = text(null)
        assertTrue(failed, failed.startsWith("Лаунчер: кэш не очищен"))
        assertTrue(failed, "сбросит расположение иконок" in failed)
        val basic = text(null, available = false)
        assertTrue(basic, "полном режиме" in basic)
        assertFalse(basic, "Хранилище" in basic)
    }
}
