package app.mcleaner.core.maintenance

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CompileProgressTest {
    private val steps = listOf(CompileStep("navi", "speed"), CompileStep("music", "speed"), CompileStep("game", "speed-profile"))

    @Test
    fun `before the first app everything waits`() {
        val p = CompileProgress(steps)
        assertEquals(listOf(CompileStage.WAITING, CompileStage.WAITING, CompileStage.WAITING), steps.map { p.stage(it.packageName) })
        assertEquals(0, p.done)
        assertEquals(3, p.total)
        assertFalse(p.checking)
    }

    @Test
    fun `done, failed, running and waiting apps at once`() {
        val p = CompileProgress(steps, results = mapOf("navi" to true, "music" to false), current = "game", currentSinceMs = 5)
        assertEquals(CompileStage.DONE, p.stage("navi"))
        assertEquals(CompileStage.FAILED, p.stage("music"))
        assertEquals(CompileStage.RUNNING, p.stage("game"))
        assertEquals(CompileStage.WAITING, p.stage("other"))
        assertEquals(2, p.done)
        assertFalse(p.checking)
    }

    @Test
    fun `after the last app the result is being checked`() {
        val p = CompileProgress(steps, results = steps.associate { it.packageName to true })
        assertTrue(p.checking)
        assertFalse(CompileProgress(emptyList()).checking)
    }
}
