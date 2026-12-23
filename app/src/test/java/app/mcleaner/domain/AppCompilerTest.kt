package app.mcleaner.domain

import app.mcleaner.core.maintenance.CompileStage
import app.mcleaner.core.maintenance.CompileStep
import app.mcleaner.core.model.ShellResult
import app.mcleaner.privileged.Privileged
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppCompilerTest {
    /** Like the root helper: a command suspends until the answer comes, and a cancelled caller does not stop it. */
    private class SlowShell : Privileged {
        val started = ArrayList<String>()
        val running = CompletableDeferred<Unit>()
        val answer = CompletableDeferred<ShellResult>()
        var results: (String) -> ShellResult? = { null }
        override val isAvailable = true
        override suspend fun exec(command: String): ShellResult {
            started += command
            results(command)?.let { return it }
            running.complete(Unit)
            return answer.await()
        }
        override suspend fun deleteCache(packageName: String, userId: Int) = false
    }

    private val saved = HashMap<String, Set<String>>()
    private val sets = object : StringSets {
        override fun get(key: String) = saved[key].orEmpty()
        override fun set(key: String, value: Set<String>) { saved[key] = value }
    }
    private val shell = SlowShell()
    private var updated = 1L
    private val compiler = AppCompiler(shell, sets, updatedAt = { updated }, now = { 0L })
    private val steps = listOf(CompileStep("navi", "speed"), CompileStep("music", "speed"))
    private val ok = ShellResult(0, "Success")

    @Test
    fun `stop waits for the app in work, records it and does not start the next one`() = runBlocking {
        withTimeout(5_000) {
            val job = launch(Dispatchers.Default) { compiler.session(steps) { compiler.run(steps) } }
            shell.running.await()
            job.cancel()
            yield()
            assertFalse("the app in work is not finished yet", job.isCompleted)
            assertEquals(CompileStage.RUNNING, compiler.progress.value?.stage("navi"))
            shell.answer.complete(ShellResult(1, "Failure: package navi could not be compiled"))
            job.join()
            assertEquals(1, shell.started.count { "compile -m" in it })
            assertEquals(setOf("navi"), compiler.refused())
            assertNull(compiler.progress.value)
        }
    }

    @Test
    fun `a rollback stopped half-way is still remembered`() = runBlocking {
        withTimeout(5_000) {
            val job = launch(Dispatchers.Default) { compiler.rollBack("navi", "quicken") }
            shell.running.await()
            job.cancel()
            shell.answer.complete(ok)
            job.join()
            assertEquals(setOf("navi"), compiler.rolledBack())
        }
    }

    @Test
    fun `a failed rollback is not remembered`() = runBlocking {
        shell.results = { ShellResult(1, "Failure") }
        assertFalse(compiler.rollBack("navi", "quicken"))
        assertEquals(emptySet<String>(), compiler.rolledBack())
        shell.results = { ok }
        assertTrue(compiler.rollBack("navi", "quicken"))
        compiler.forgetRollback("navi")
        assertEquals(emptySet<String>(), compiler.rolledBack())
    }

    /** The weekly run and a run by hand share one progress: the second waits for the first. */
    @Test
    fun `two runs do not overlap`() = runBlocking {
        withTimeout(5_000) {
            val first = launch(Dispatchers.Default) { compiler.session(steps.take(1)) { compiler.run(steps.take(1)) } }
            shell.running.await()
            val second = launch(Dispatchers.Default) { compiler.session(steps.drop(1)) { compiler.run(steps.drop(1)) } }
            repeat(20) { yield() }
            assertEquals(1, shell.started.size)
            assertEquals("navi", compiler.progress.value?.current)
            shell.answer.complete(ok)
            first.join()
            second.join()
            assertEquals(2, shell.started.size)
            second.cancelAndJoin()
        }
    }

    @Test
    fun `results of a full run`() = runBlocking {
        shell.results = { if ("navi" in it) ok else ShellResult(1, "Failure: package music could not be compiled") }
        val done = compiler.session(steps) { compiler.run(steps) }
        assertEquals(mapOf("navi" to true, "music" to false), done)
        assertEquals(setOf("music"), compiler.refused())
        compiler.forgetRefusal("music")
        assertEquals(emptySet<String>(), compiler.refused())
    }

    @Test
    fun `a rollback returns the state before the compile`() = runBlocking {
        shell.results = { ok }
        val all = listOf("light", "byProfile", "none", "unknown").map { CompileStep(it, "speed") }
        compiler.run(all, before = mapOf("light" to "quicken", "byProfile" to "speed-profile", "none" to "run-from-apk"))
        assertEquals(mapOf("light" to "quicken", "byProfile" to "speed-profile", "none" to "quicken"), compiler.rollbackTargets())
        assertTrue(compiler.rollBack("byProfile", "speed-profile"))
        assertTrue(shell.started.last(), "-m speed-profile" in shell.started.last())
        // Used up: the next compile saves it anew.
        assertEquals(setOf("light", "none"), compiler.rollbackTargets().keys)
    }

    /** An update resets the app, so what was before the older compile means nothing. */
    @Test
    fun `the saved state is dropped once the app updates`() = runBlocking {
        shell.results = { ok }
        compiler.run(steps.take(1), before = mapOf("navi" to "speed-profile"))
        updated = 2L
        assertEquals(emptyMap<String, String>(), compiler.rollbackTargets())
    }

    /** The update time of a system app may stay the same after a firmware update. */
    @Test
    fun `the saved state is dropped once the firmware updates`() = runBlocking {
        shell.results = { ok }
        compiler.run(steps.take(1), before = mapOf("navi" to "quicken"))
        val newFirmware = AppCompiler(shell, sets, updatedAt = { updated }, now = { 0L }, firmware = "2")
        assertEquals(emptyMap<String, String>(), newFirmware.rollbackTargets())
    }

    /** After a timeout or a dead Shizuku the system may still finish the compile: the app needs its way back. */
    @Test
    fun `the state is saved even if the compile gives no answer`() = runBlocking {
        shell.results = { ShellResult(-1, "") }
        compiler.run(steps.take(1), before = mapOf("navi" to "verify"))
        assertEquals(mapOf("navi" to "verify"), compiler.rollbackTargets())
    }

    @Test
    fun `the chosen mode is remembered until the automatic one is chosen`() {
        compiler.setMode("navi", "speed-profile")
        compiler.setMode("music", "speed")
        compiler.setMode("navi", "speed")
        assertEquals(mapOf("navi" to "speed", "music" to "speed"), AppCompiler(shell, sets, updatedAt = { updated }, now = { 0L }).modes())
        compiler.setMode("navi", null)
        assertEquals(mapOf("music" to "speed"), compiler.modes())
    }

    /** It ends up in a shell command. */
    @Test
    fun `a saved mode that is not offered is ignored`() {
        saved["compile_mode"] = setOf("navi|speed; reboot", "music|speed", "broken")
        assertEquals(mapOf("music" to "speed"), compiler.modes())
    }
}
