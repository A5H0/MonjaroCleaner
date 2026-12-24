package app.mcleaner.domain

import app.mcleaner.core.launcher.AppliedLayout
import app.mcleaner.core.launcher.CheckState
import app.mcleaner.core.launcher.Place
import app.mcleaner.ui.icons.IconTexts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LauncherWatchTest {
    @Test
    fun `what was applied survives MCleaner's restart`() {
        val a = AppliedLayout(
            files = mapOf("cdu_pa_77090126" to Place(1, 0, 0), "cdu_pa_-1574518599" to Place(6, 4, 0)),
            titles = mapOf("cdu_pa_77090126" to "Телефон", "cdu_pa_-1574518599" to "Навигатор | Я.Музыка 70/30"),
            baseMaxId = 34364,
            at = 1798112965155,
        )
        assertEquals(a, LauncherWatch.decode(LauncherWatch.encode(a)))
        assertEquals(a.copy(baseMaxId = null), LauncherWatch.decode(LauncherWatch.encode(a.copy(baseMaxId = null))))
        assertNull(LauncherWatch.decode("{"))
    }

    @Test
    fun `the user is told why the layout went back`() {
        assertEquals(
            "Иконки: окно приложений показало другой порядок (GMC, DVR) — прежняя раскладка возвращена.",
            IconTexts.rolledBack(WatchState.RolledBack(CheckState.WRONG, listOf("GMC", "DVR"), restored = true)),
        )
        assertTrue(IconTexts.rolledBack(WatchState.RolledBack(CheckState.CRASHED, emptyList(), restored = false)).contains("/data/local/tmp/mcleaner-launcher/before-apply"))
        assertEquals(
            "Записано. Из базы лаунчера убрано старых копий раскладки: 34291 строк. Откройте окно приложений («4 квадратика»).",
            IconTexts.applied(ApplyResult.Applied(AppliedLayout(emptyMap(), emptyMap(), 1, 0), BaseCleanup.REMOVED, 34291)),
        )
        assertEquals("Ничего не изменено: окно приложений не закрылось.", IconTexts.applied(ApplyResult.NotStarted("stop")))
    }
}
