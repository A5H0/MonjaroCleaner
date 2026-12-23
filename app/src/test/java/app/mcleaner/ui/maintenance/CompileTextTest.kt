package app.mcleaner.ui.maintenance

import app.mcleaner.core.maintenance.CompileProgress
import app.mcleaner.core.maintenance.CompileStage
import app.mcleaner.core.maintenance.CompileStep
import org.junit.Assert.assertEquals
import org.junit.Test

class CompileTextTest {
    @Test
    fun `profile to full gives a small gain`() {
        assertEquals(
            "по профилю → полностью: разница будет небольшой",
            CompileText.outcome("speed-profile", "speed", ok = true),
        )
    }

    @Test
    fun `not compiled before gives the biggest gain`() {
        assertEquals(
            "не скомпилировано → по профилю: должно открываться заметно быстрее",
            CompileText.outcome("run-from-apk", "speed-profile", ok = true),
        )
    }

    @Test
    fun `light before gives a noticeable gain`() {
        assertEquals(
            "облегчённо → полностью: должно открываться быстрее",
            CompileText.outcome("quicken", "speed", ok = true),
        )
    }

    @Test
    fun `unchanged state`() {
        assertEquals("по профилю: без изменений", CompileText.outcome("speed-profile", "speed-profile", ok = true))
    }

    @Test
    fun `refused by Android`() {
        assertEquals(
            "Android отказался компилировать — пропущу, пока приложение не обновится",
            CompileText.outcome("run-from-apk", "run-from-apk", ok = false, refused = true),
        )
    }

    /** A dead Shizuku or a timeout is not Android's refusal: the app stays in the plan. */
    @Test
    fun `other errors are retried next time`() {
        assertEquals(
            "не удалось скомпилировать — попробую в следующий раз",
            CompileText.outcome("quicken", "quicken", ok = false, refused = false),
        )
    }

    @Test
    fun `launch times`() {
        assertEquals("запуск 800 → 600 мс, быстрее на 25 %", CompileText.launch(800, 600))
        assertEquals("запуск 800 → 780 мс, без заметной разницы", CompileText.launch(800, 780))
        assertEquals("запуск 500 → 600 мс, медленнее на 20 % (разброс замера)", CompileText.launch(500, 600))
        assertEquals("запуск до: 800 мс, после: не замерен", CompileText.launch(800, null))
    }

    @Test
    fun `what the run is doing now`() {
        val steps = listOf(CompileStep("navi", "speed"), CompileStep("game", "speed-profile"))
        val name = { pkg: String -> if (pkg == "navi") "Навигатор" else pkg }
        assertEquals("Готовлюсь к компиляции…", CompileText.headline(CompileProgress(steps), name))
        assertEquals("Компилирую: Навигатор", CompileText.headline(CompileProgress(steps, current = "navi"), name))
        assertEquals("Проверяю результат…", CompileText.headline(CompileProgress(steps, mapOf("navi" to true, "game" to true)), name))
    }

    @Test
    fun `the state of one app in the run`() {
        assertEquals("ждёт", CompileText.stage(CompileStage.WAITING, "quicken", "speed"))
        assertEquals("облегчённо → полностью", CompileText.stage(CompileStage.RUNNING, "quicken", "speed"))
        assertEquals("готово: полностью", CompileText.stage(CompileStage.DONE, "quicken", "speed"))
        assertEquals("не удалось", CompileText.stage(CompileStage.FAILED, "quicken", "speed"))
    }

    @Test
    fun `time spent on the current app`() {
        assertEquals("0:00", CompileText.elapsed(-5))
        assertEquals("0:07", CompileText.elapsed(7_900))
        assertEquals("2:05", CompileText.elapsed(125_000))
    }

    @Test
    fun `the block in one line`() {
        assertEquals("готово 5 из 19", CompileText.summary(ready = 5, total = 19))
        assertEquals("", CompileText.summary(ready = 0, total = 0))
    }

    @Test
    fun `my apps in one line`() {
        assertEquals("стоит ускорить 2", CompileText.mine(plan = 2, refused = 1))
        assertEquals("не компилируются 1", CompileText.mine(plan = 0, refused = 1))
        assertEquals("всё готово", CompileText.mine(plan = 0, refused = 0))
    }

    @Test
    fun `system apps in one line`() {
        assertEquals("можно ускорить 13 из 14", CompileText.system(13, 14))
    }

    @Test
    fun `the mode menu`() {
        assertEquals("Авто: по профилю", CompileText.auto("speed-profile"))
        assertEquals("облегчённо → полностью", CompileText.target("quicken", "speed", chosen = false))
        assertEquals("облегчённо → полностью, ваш выбор", CompileText.target("quicken", "speed", chosen = true))
    }
}
