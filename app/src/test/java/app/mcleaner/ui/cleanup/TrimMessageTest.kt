package app.mcleaner.ui.cleanup

import app.mcleaner.domain.Kept
import app.mcleaner.domain.TrimResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TrimMessageTest {
    private fun text(trimmed: Boolean, kept: Kept?, backupFailed: Boolean = false) =
        TrimMessage.text(TrimResult(trimmed, backupFailed, kept?.let { mapOf("ecarx.launcher3" to it) }.orEmpty()))

    @Test
    fun `cleared and the layout put back`() {
        assertEquals("Кэш всех приложений очищен. Расположение иконок в окне всех приложений сохранено", text(true, Kept.RESTORED))
        assertEquals("Кэш всех приложений очищен", text(true, Kept.NOTHING))
        assertEquals("Кэш всех приложений очищен", text(true, Kept.UNTOUCHED))
    }

    @Test
    fun `no copy - nothing cleared`() {
        val t = text(false, null, backupFailed = true)
        assertTrue(t, t.startsWith("Кэш не очищен: не удалось сохранить расположение иконок"))
    }

    @Test
    fun `layout not put back - says where the copy is`() {
        val t = text(true, Kept.RESTORE_FAILED)
        assertTrue(t, t.startsWith("Кэш всех приложений очищен, но у лаунчера магнитолы не удалось вернуть расположение иконок"))
        assertTrue(t, "/data/local/tmp/mcleaner-keep" in t)
    }

    @Test
    fun `trim failed`() {
        assertEquals("Не удалось очистить кэш", text(false, Kept.UNTOUCHED))
        assertTrue(text(false, Kept.RESTORE_FAILED).startsWith("Не удалось очистить кэш. У лаунчера магнитолы не удалось вернуть"))
    }
}
