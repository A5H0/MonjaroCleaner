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
}
