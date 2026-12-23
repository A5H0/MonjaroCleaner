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

    private fun withSystem(before: Map<String, String> = emptyMap(), rolledBack: Set<String> = emptySet()) = CompileOverview.of(
        statuses = statuses + mapOf("settings" to "quicken", "phone" to "speed", "radio" to "speed", "hidden" to "quicken"),
        userApps = userApps, important = setOf("navi", "music"), refused = emptySet(), rolledBack = rolledBack,
        systemApps = setOf("settings", "phone", "radio", "no.code"), prebuilt = setOf("settings", "phone", "hidden"),
        before = before,
    )

    /** The weekly run and «Выбрать все» work with the plan: system apps must never get into it by themselves. */
    @Test
    fun `system apps are offered apart from the plan`() {
        val o = withSystem()
        assertEquals(listOf(CompileStep("settings", "speed")), o.system)
        assertEquals(setOf("navi", "phone", "radio"), o.ready)
        assertEquals(setOf("music", "game", "chat"), o.plan.map { it.packageName }.toSet())
    }

    @Test
    fun `a rollback goes to the state before the compile`() {
        // Not known: an own app can still go to the light state, for a system app that could be worse than new.
        assertEquals(mapOf("navi" to "quicken"), withSystem().rollBackTo)
        val saved = mapOf("navi" to "speed-profile", "radio" to "speed-profile", "settings" to "quicken")
        assertEquals(mapOf("navi" to "speed-profile", "radio" to "speed-profile"), withSystem(saved).rollBackTo)
        // A failed second compile saved the state it is in now: the own app still has the light one.
        assertEquals(mapOf("navi" to "quicken"), withSystem(mapOf("navi" to "speed")).rollBackTo)
        // The firmware update brought it compiled since; and nothing to go back to.
        assertEquals(mapOf("navi" to "quicken"), withSystem(mapOf("phone" to "quicken", "radio" to "speed")).rollBackTo)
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

    /** They are shown under «Системные приложения», not among the user's own. */
    @Test
    fun `refused system apps are told apart`() {
        val o = CompileOverview.of(
            statuses, userApps, important = setOf("navi", "launcher"), refused = setOf("chat", "system", "launcher", "game"),
            rolledBack = setOf("game"), systemApps = setOf("system", "launcher"),
        )
        assertEquals(setOf("chat", "launcher"), o.refused)
        assertEquals(setOf("system"), o.refusedSystem)
    }

    private fun withModes(modes: Map<String, String>) = CompileOverview.of(
        statuses = mapOf("navi" to "quicken", "game" to "speed-profile", "chat" to "speed", "settings" to "quicken", "phone" to "speed-profile"),
        userApps = setOf("navi", "game", "chat"), important = setOf("navi"), refused = emptySet(), rolledBack = emptySet(),
        systemApps = setOf("settings", "phone"), modes = modes,
    )

    @Test
    fun `without a choice the mode is picked by MCleaner`() {
        val o = withModes(emptyMap())
        assertEquals(listOf(CompileStep("navi", "speed")), o.plan)
        assertEquals(listOf(CompileStep("settings", "speed")), o.system)
        assertEquals(emptyMap<String, String>(), o.chosen)
    }

    @Test
    fun `the user's choice replaces the mode`() {
        val o = withModes(mapOf("navi" to "speed-profile", "settings" to "speed-profile"))
        assertEquals(listOf(CompileStep("navi", "speed-profile")), o.plan)
        assertEquals(listOf(CompileStep("settings", "speed-profile")), o.system)
    }

    @Test
    fun `a prepared app goes back to its list when the user wants it fully`() {
        val o = withModes(mapOf("game" to "speed", "phone" to "speed"))
        assertEquals(listOf(CompileStep("navi", "speed"), CompileStep("game", "speed")), o.plan)
        assertEquals(listOf(CompileStep("phone", "speed"), CompileStep("settings", "speed")), o.system.sortedBy { it.packageName })
        assertEquals(setOf("chat"), o.ready)
    }

    /** Going down is what «Откатить» is for; the weekly run must not undo a full compile. */
    @Test
    fun `an app compiled better than chosen is left alone`() {
        val o = withModes(mapOf("chat" to "speed-profile"))
        assertEquals(true, "chat" in o.ready)
    }

    /** The menu says what «Авто» would do: the target, or the state now when that is good enough. */
    @Test
    fun `the automatic mode is known whatever is chosen`() {
        val auto = mapOf("navi" to "speed", "game" to "speed-profile", "chat" to "speed", "settings" to "speed", "phone" to "speed-profile")
        assertEquals(auto, withModes(emptyMap()).auto)
        assertEquals(auto, withModes(mapOf("navi" to "speed-profile", "game" to "speed", "phone" to "speed")).auto)
    }

    @Test
    fun `the choices of apps on the lists are given back`() {
        assertEquals(mapOf("game" to "speed"), withModes(mapOf("game" to "speed", "gone" to "speed")).chosen)
    }
}
