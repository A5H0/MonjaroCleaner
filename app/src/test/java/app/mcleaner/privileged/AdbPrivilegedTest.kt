package app.mcleaner.privileged

import app.mcleaner.core.access.AdbState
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
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger

class AdbPrivilegedTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val gate = CountDownLatch(1)
    private val commands = CopyOnWriteArrayList<String>()
    private val waits = CopyOnWriteArrayList<Int>()

    @Volatile
    private var known = true

    /** What a try does; the last one repeats. */
    private val script = ArrayDeque<() -> AdbOpen>()
    private val helperEnds = CopyOnWriteArrayList<PipedOutputStream>()

    @After
    fun tearDown() {
        gate.countDown()
        scope.cancel()
    }

    private fun helper(uid: Int, checkOut: String = "$uid\n/storage/emulated/0/Android/data\npackage:/x\nservices-ok"): AdbOpen {
        val toHelper = PipedOutputStream()
        val helperIn = PipedInputStream(toHelper, 1 shl 16)
        val fromHelper = PipedOutputStream()
        val appIn = PipedInputStream(fromHelper, 1 shl 16)
        helperEnds += fromHelper
        val ops = object : RootOps {
            override fun exec(command: String, timeoutMs: Long): String {
                commands += command
                if (command == "slow") gate.await()
                return if (command.startsWith("id -u; ls")) "0\n$checkOut" else "0\nuid$uid $command"
            }
            override fun deleteCache(packageName: String, userId: Int) = true
            override fun removeTasks(packageNames: List<String>, userId: Int) = 0
        }
        Thread { RootHost.serve(helperIn, fromHelper, uid, ops); runCatching { fromHelper.close() } }.apply { isDaemon = true; start() }
        return AdbOpen.Opened(appIn, toHelper)
    }

    private fun adb(vararg tries: () -> AdbOpen, greetingMs: Long = 5_000, pause: (Int) -> Long? = { 10L }): AdbPrivileged {
        script.addAll(tries)
        return AdbPrivileged(
            scope, known = { known }, setKnown = { known = it }, byHandWaitMs = 30, backgroundWaitMs = 8, greetingMs = greetingMs,
            now = { System.nanoTime() / 1_000_000 }, pause = pause, sdk = 28,
        ) { wait ->
            waits += wait
            synchronized(script) { if (script.size > 1) script.removeFirst() else script.first() }()
        }
    }

    private suspend fun AdbPrivileged.await(s: AdbState) = withTimeout(5_000) { state.first { it == s } }

    @Test
    fun `root where the unit has it, ADB rights otherwise`() = runBlocking {
        val root = adb({ helper(0) })
        root.refresh()
        root.await(AdbState.ROOT)
        assertEquals("uid0 pm list", root.exec("pm list").out)
        script.clear()
        val shell = adb({ helper(2000) })
        shell.refresh()
        shell.await(AdbState.SHELL)
        assertTrue(shell.isAvailable)
        assertEquals("uid2000 pm list", shell.exec("pm list").out)
    }

    @Test
    fun `keeps looking while ADB is off, as after a boot`() = runBlocking {
        val a = adb({ AdbOpen.NoNetworkAdb }, { AdbOpen.NoNetworkAdb }, { helper(0) })
        a.refresh()
        a.await(AdbState.ROOT)
        assertEquals(listOf(8, 8, 8), waits.toList())
    }

    @Test
    fun `a request cuts the rest between two tries short`() = runBlocking {
        val a = adb({ AdbOpen.NoNetworkAdb }, { helper(0) }, pause = { 60_000L })
        a.refresh()
        a.await(AdbState.OFF)
        a.refresh()
        a.await(AdbState.ROOT)
        Unit
    }

    @Test
    fun `the first question only comes when the app is opened`() = runBlocking {
        known = false
        val a = adb({ helper(0) })
        assertEquals(AdbState.NOT_AUTHORIZED, a.state.value)
        a.refresh()
        delay(200)
        assertTrue(waits.isEmpty())
        a.onAppOpened()
        a.await(AdbState.ROOT)
        assertEquals(listOf(30), waits.toList())
        assertTrue(known)
    }

    @Test
    fun `a permission taken back is not asked for over and over`() = runBlocking {
        val a = adb({ AdbOpen.NotAuthorized })
        a.refresh()
        withTimeout(5_000) { while (known) delay(10) }
        delay(200)
        assertEquals(3, waits.size)
        a.refresh()
        delay(100)
        assertEquals(3, waits.size)
        assertEquals(AdbState.NOT_AUTHORIZED, a.state.value)
    }

    @Test
    fun `a lost connection fails the command, does not repeat it, and is made anew`() = runBlocking {
        val a = adb({ helper(0) })
        a.refresh()
        a.await(AdbState.ROOT)
        val slow = async(Dispatchers.IO) { a.execLong("slow", 60_000) }
        withTimeout(5_000) { while ("slow" !in commands) delay(10) }
        helperEnds.first().close()
        assertFalse(withTimeout(5_000) { slow.await() }.ok)
        withTimeout(5_000) { while (waits.size < 2 || !a.isAvailable) delay(10) }
        assertEquals("uid0 next", a.exec("next").out)
        assertEquals(1, commands.count { it == "slow" })
    }

    @Test
    fun `a helper that says nothing or lacks access does not count`() = runBlocking {
        val silent = AtomicInteger()
        val a = adb({
            silent.incrementAndGet()
            val app = PipedOutputStream()
            AdbOpen.Opened(PipedInputStream(app), object : java.io.OutputStream() {
                override fun write(b: Int) {}
                override fun close() = app.close()
            })
        }, greetingMs = 100, pause = { null })
        a.refresh()
        a.await(AdbState.FAILED)
        assertEquals("помощник не запустился", a.problem)
        script.clear()
        val b = adb({ helper(2000, "2000\nservices-ok") }, pause = { null })
        b.refresh()
        b.await(AdbState.FAILED)
        assertEquals("не хватает доступа: память, список приложений", b.problem)
        assertFalse(b.exec("x").ok)
    }

    @Test
    fun `tasks are removed through stacks when only ADB rights are there`() = runBlocking {
        val a = adb({ helper(2000) })
        a.refresh()
        a.await(AdbState.SHELL)
        a.removeTasks(listOf("com.a"), 0)
        assertTrue("am stack list" in commands)
    }

    @Test
    fun `the helper is started through su 0 only where that gives root`() {
        assertEquals(
            "if [ \"\$(su 0 id -u </dev/null 2>/dev/null)\" = 0 ]; then exec su 0 sh -c ${shellQuote(RootLink.startCommand("/a.apk"))}; else ${RootLink.startCommand("/a.apk")}; fi",
            AdbPrivileged.startCommand("/a.apk"),
        )
    }

    @Test
    fun `the start command works in a real shell, with and without su`() {
        fun run(su: String?): String {
            val dir = java.nio.file.Files.createTempDirectory("adb").toFile()
            fun tool(name: String, body: String) = java.io.File(dir, name).apply { writeText("#!/bin/sh\n$body\n"); setExecutable(true) }
            tool("app_process", "echo \"helper ${'$'}CLASSPATH as ${'$'}{WHO:-shell}\"")
            if (su != null) tool("su", su)
            val p = ProcessBuilder("/bin/sh", "-c", AdbPrivileged.startCommand("/data/app/it's.apk")).redirectErrorStream(true)
            p.environment()["PATH"] = "${dir.path}:/usr/bin:/bin"
            return p.start().inputStream.bufferedReader().readText().trim().lines().last()
        }
        assertEquals("helper /data/app/it's.apk as root", run("shift; if [ \"${'$'}1\" = id ]; then echo 0; else WHO=root exec \"${'$'}@\"; fi"))
        assertEquals("helper /data/app/it's.apk as shell", run("exit 1"))
    }
}
