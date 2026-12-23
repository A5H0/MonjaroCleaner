package app.mcleaner.core.maintenance

import org.junit.Assert.assertEquals
import org.junit.Test

class CompileOverviewTest {
    private val statuses = mapOf("navi" to "speed", "music" to "quicken", "game" to "quicken", "chat" to "run-from-apk", "system" to "speed")
    private val userApps = setOf("navi", "music", "game", "chat")

    private fun of(refused: Set<String> = emptySet(), rolledBack: Set<String> = emptySet(), statuses: Map<String, String> = this.statuses) =
        CompileOverview.of(statuses, userApps, important = setOf("navi", "music"), refused = refused, rolledBack = rolledBack)

    @Test
    fun `each app is in one list only`() {
        val o = of(refused = setOf("chat"), rolledBack = setOf("game"))
        assertEquals(listOf(CompileStep("music", "speed")), o.plan)
        assertEquals(setOf("navi"), o.ready)
        assertEquals(setOf("chat"), o.refused)
        assertEquals(setOf("game"), o.rolledBack)
    }

    /** Otherwise the weekly run would compile it again. */
    @Test
    fun `a rolled back app is not compiled, whatever its state`() {
        for (state in listOf("run-from-apk", "quicken", "speed-profile", "speed")) {
            val o = of(rolledBack = setOf("navi"), statuses = statuses + ("navi" to state))
            assertEquals(setOf("navi"), o.rolledBack)
            assertEquals(false, "navi" in o.ready || o.plan.any { it.packageName == "navi" })
        }
    }

    @Test
    fun `rolled back wins over refused`() {
        val o = of(refused = setOf("chat"), rolledBack = setOf("chat"))
        assertEquals(emptySet<String>(), o.refused)
        assertEquals(setOf("chat"), o.rolledBack)
    }

    private fun withSystem(rolledBack: Set<String> = emptySet(), wasLight: Set<String> = emptySet()) = CompileOverview.of(
        statuses = statuses + mapOf("settings" to "quicken", "phone" to "speed", "radio" to "speed", "hidden" to "quicken"),
        userApps = userApps, important = setOf("navi", "music"), refused = emptySet(), rolledBack = rolledBack,
        systemApps = setOf("settings", "phone", "radio", "no.code"), prebuilt = setOf("settings", "phone", "hidden"),
        wasLight = wasLight,
    )

    /** The weekly run and «Выбрать все» work with the plan: system apps must never get into it by themselves. */
    @Test
    fun `system apps are offered apart from the plan`() {
        val o = withSystem()
        assertEquals(listOf(CompileStep("settings", "speed")), o.system)
        assertEquals(setOf("navi", "phone", "radio"), o.ready)
        assertEquals(setOf("music", "game", "chat"), o.plan.map { it.packageName }.toSet())
    }

    /** The rollback gives the light state: a system app that came better than that would end up worse than new. */
    @Test
    fun `a system app can be rolled back only if MCleaner found it light`() {
        assertEquals(setOf("navi"), withSystem().canRollBack)
        assertEquals(setOf("navi", "radio"), withSystem(wasLight = setOf("radio", "settings")).canRollBack)
        // The firmware update brought it compiled since.
        assertEquals(setOf("navi"), withSystem(wasLight = setOf("phone")).canRollBack)
    }

    @Test
    fun `a rolled back system app is not offered`() {
        assertEquals(emptyList<CompileStep>(), withSystem(rolledBack = setOf("settings")).system)
    }

    @Test
    fun `a whitelisted system app stays in the plan only`() {
        val o = CompileOverview.of(mapOf("maps" to "quicken"), emptySet(), setOf("maps"), emptySet(), emptySet(), systemApps = setOf("maps"))
        assertEquals(listOf(CompileStep("maps", "speed")), o.plan)
        assertEquals(emptyList<CompileStep>(), o.system)
    }

    /** «N из M» counts only what MCleaner can offer: services without an icon and apps without code are left out. */
    @Test
    fun `the counters leave out what is never offered`() {
        val o = withSystem(rolledBack = setOf("game"))
        // navi, music, game, chat; settings, phone, radio
        assertEquals(7, o.total)
        assertEquals(3, o.systemTotal)
        assertEquals(o.total, (o.ready + o.refused + o.rolledBack + o.plan.map { it.packageName } + o.system.map { it.packageName }).size)
    }
}
