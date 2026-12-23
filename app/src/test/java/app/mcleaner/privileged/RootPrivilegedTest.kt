package app.mcleaner.privileged

import app.mcleaner.core.access.RootState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/** Real processes: a script in place of the root manager's binary, and the helper in a JVM of its own. */
class RootPrivilegedTest {
    @get:Rule
    val tmp = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val worked = AtomicInteger()
    private val gaveUp = AtomicInteger()

    @After
    fun tearDown() = scope.cancel()

    private fun manager(body: String, name: String = "manager"): String = File(tmp.root, name).apply {
        writeText("#!/bin/sh\necho x >> '${tmp.root}/asked'\n$body\n")
        setExecutable(true)
    }.path

    private fun asked() = File(tmp.root, "asked").takeIf { it.exists() }?.readLines()?.size ?: 0

    private fun helper(uid: Int = 0) = manager(
        "echo ${RootLink.SU_OK}\nexec '${System.getProperty("java.home")}/bin/java' -cp '${System.getProperty("java.class.path")}' " +
            "app.mcleaner.privileged.TestHelper $uid '${tmp.root}/pid'",
    )

    private fun root(vararg paths: String, waitMs: Long = 20_000, tries: Int = 5, failedBefore: RootState? = null) = RootPrivileged(
        "/x/base.apk", scope, listOf("/nowhere/x", *paths), byHandWaitMs = waitMs, backgroundWaitMs = waitMs,
        now = { System.nanoTime() / 1_000_000 }, pause = { if (it < tries) 50L else null }, failedBefore = failedBefore, onGaveUp = { gaveUp.incrementAndGet() },
    ) { worked.incrementAndGet() }

    private suspend fun RootPrivileged.await(s: RootState) = withTimeout(30_000) { state.first { it == s } }

    @Test
    fun `nothing is asked until the user turns it on`() = runBlocking {
        assertEquals(RootState.NO_SU, root("/nowhere/y").state.value)
        assertEquals(RootState.NO_SU, root("/nowhere/y").connectByHand())
        val r = root(helper())
        r.refresh()
        delay(300)
        assertEquals(RootState.OFF, r.state.value)
        assertFalse(r.isAvailable)
        assertEquals(-1, r.exec("id").code)
        assertEquals(0, asked())
    }

    @Test
    fun `turned on it runs commands through one helper, turned off the helper ends`() = runBlocking {
        val r = root(helper())
        assertEquals(RootState.READY, r.connectByHand())
        r.setEnabled(true)
        repeat(5) { assertEquals("ran $it", r.exec("$it").out) }
        assertTrue(r.deleteCache("com.a", 0))
        assertEquals(1, asked())
        assertEquals(1, worked.get())
        val pid = File(tmp.root, "pid").readText().toLong()
        r.setEnabled(false)
        r.await(RootState.OFF)
        withTimeout(10_000) { while (ProcessHandle.of(pid).map { it.isAlive }.orElse(false)) delay(50) }
        assertEquals(-1, r.exec("id").code)
    }

    @Test
    fun `a killed helper is started again`() = runBlocking {
        val r = root(helper())
        r.setEnabled(true)
        r.await(RootState.READY)
        ProcessHandle.of(File(tmp.root, "pid").readText().toLong()).get().destroyForcibly()
        withTimeout(30_000) { while (worked.get() < 2) delay(50) }
        r.await(RootState.READY)
        assertEquals("ran a", r.exec("a").out)
    }

    @Test
    fun `turned off during a try it stays off at once`() = runBlocking {
        val r = root(manager("exec sleep 30"))
        r.setEnabled(true)
        r.await(RootState.CONNECTING)
        withTimeout(5_000) { while (asked() == 0) delay(20) }
        r.setEnabled(false)
        withTimeout(5_000) { r.state.first { it == RootState.OFF } }

        val slow = root(manager("sleep 1; . '${helper().let { File(it).copyTo(File(tmp.root, "real")).path }}'", name = "slow"))
        slow.setEnabled(true)
        val byHand = scope.async { slow.connectByHand() }
        slow.await(RootState.CONNECTING)
        delay(200)
        slow.setEnabled(false)
        assertEquals(RootState.OFF, withTimeout(10_000) { byHand.await() })
        assertEquals(RootState.OFF, slow.state.value)
        assertEquals(0, worked.get())
        assertEquals("the user turned it off", 0, gaveUp.get())
    }

    @Test
    fun `turned off and on again it connects`() = runBlocking {
        val r = root(helper())
        r.setEnabled(true)
        r.setEnabled(false)
        r.setEnabled(true)
        r.await(RootState.READY)
        delay(300)
        assertEquals(RootState.READY, r.state.value)
        assertEquals("ran a", r.exec("a").out)
    }

    @Test
    fun `background tries stay connecting until the last, then rest`() = runBlocking {
        val r = root(manager("exit 1"), tries = 3)
        r.setEnabled(true)
        r.await(RootState.CONNECTING)
        val next = withTimeout(20_000) { r.state.first { it != RootState.CONNECTING } }
        assertEquals(RootState.DENIED, next)
        assertEquals(3, asked())
        r.refresh()
        delay(300)
        assertEquals("not again right away", 3, asked())
        assertEquals("told once", 1, gaveUp.get())
    }

    @Test
    fun `a binary that turns us down at once does not hide a working one`() = runBlocking {
        val r = root(manager("exit 1", name = "debug"), helper())
        assertEquals(RootState.READY, r.connectByHand())
        val locked = File(manager("exit 1", name = "locked")).apply { setExecutable(false) }.path
        assertEquals("not for us", RootState.NO_SU, root(locked).state.value)
    }

    @Test
    fun `an earlier refusal is remembered, a unit without root has none`() {
        assertEquals(RootState.DENIED, root(helper(), failedBefore = RootState.DENIED).state.value)
        assertEquals(RootState.NO_SU, root(failedBefore = RootState.DENIED).state.value)
    }

    @Test
    fun `a root manager that is gone is reported`() = runBlocking {
        val r = root()
        r.setEnabled(false)
        assertEquals(0, gaveUp.get())
        r.setEnabled(true)
        r.setEnabled(true)
        r.refresh()
        assertFalse(withTimeout(1_000) { r.awaitReady(10_000) })
        assertEquals(1, gaveUp.get())
        assertEquals(RootState.NO_SU, r.state.value)
    }

    @Test
    fun `waiting for root is not fooled by how an earlier try ended`() = runBlocking {
        val r = root(helper(), failedBefore = RootState.DENIED)
        assertFalse("not turned on: nothing to wait for", withTimeout(1_000) { r.awaitReady(10_000) })
        r.setEnabled(true)
        assertTrue(r.awaitReady(20_000))
        assertEquals("ran a", r.exec("a").out)
        val refused = root(manager("exit 1", name = "no"), tries = 2)
        refused.setEnabled(true)
        assertFalse(withTimeout(10_000) { refused.awaitReady(60_000) })
    }

    @Test
    fun `no other try starts during one by hand or right after its failure`() = runBlocking {
        val r = root(manager("sleep 1; exit 1"), tries = 1)
        r.setEnabled(true)
        r.await(RootState.DENIED)
        assertEquals(1, asked())
        val byHand = scope.async { r.connectByHand() }
        r.await(RootState.CONNECTING)
        repeat(3) { r.refresh(); delay(100) }
        assertEquals(RootState.DENIED, byHand.await())
        r.refresh()
        delay(500)
        assertEquals(2, asked())
    }

    @Test
    fun `a helper that keeps dying is left alone after a few times`() = runBlocking {
        val r = root(helper())
        r.setEnabled(true)
        for (i in 1..3) {
            withTimeout(30_000) { while (worked.get() < i || !r.isAvailable) delay(20) }
            ProcessHandle.of(File(tmp.root, "pid").readText().toLong()).get().destroyForcibly()
            withTimeout(5_000) { r.state.first { it != RootState.READY } }
        }
        delay(1_000)
        assertEquals(3, worked.get())
        assertEquals(RootState.FAILED, r.state.value)
        assertEquals(1, gaveUp.get())
    }

    @Test
    fun `refusal, silence, a broken helper and too little access are told apart`() = runBlocking {
        assertEquals(RootState.DENIED, root(manager("echo 'Permission denied' >&2; exit 1")).connectByHand())
        assertEquals(RootState.DENIED, root(manager("exec sleep 30"), waitMs = 700).connectByHand())
        val broken = root(manager("echo ${RootLink.SU_OK}; exit 1"))
        assertEquals(RootState.FAILED, broken.connectByHand())
        assertNotNull(broken.problem)
        val weak = root(helper(uid = 2000))
        assertEquals(RootState.FAILED, weak.connectByHand())
        assertTrue(weak.problem!!, "uid 2000" in weak.problem!!)
        assertFalse(weak.isAvailable)
        assertEquals(0, worked.get())
    }
}

/** Stands in for RootMain, which needs Android. */
object TestHelper {
    @JvmStatic
    fun main(args: Array<String>) {
        File(args[1]).writeText(ProcessHandle.current().pid().toString())
        val check = "0\n${args[0]}\n/storage/emulated/0/Android/data\npackage:/x/base.apk\nservices-ok\n"
        RootHost.serve(System.`in`, System.out, args[0].toInt(), object : RootOps {
            override fun exec(command: String, timeoutMs: Long) = if (command.startsWith("id -u")) check else "0\nran $command"
            override fun deleteCache(packageName: String, userId: Int) = true
            override fun removeTasks(packageNames: List<String>, userId: Int) = 0
        })
        kotlin.system.exitProcess(0)
    }
}
