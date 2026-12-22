package app.mcleaner.privileged

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.util.concurrent.CountDownLatch

/** Both ends of the pipe to the root helper, joined in one process. */
class RootLinkTest {
    private val toHelper = PipedOutputStream()
    private val helperIn = PipedInputStream(toHelper, 1 shl 16)
    private val fromHelper = PipedOutputStream()
    private val appIn = PipedInputStream(fromHelper, 1 shl 16)
    private val gate = CountDownLatch(1)

    private val ops = object : RootOps {
        override fun exec(command: String, timeoutMs: Long): String = when (command) {
            "slow" -> { gate.await(); "0\nslow done" }
            "throw" -> error("boom")
            "big" -> "0\n" + "ы".repeat(150_000)
            else -> "0\n$command/$timeoutMs"
        }
        override fun deleteCache(packageName: String, userId: Int) = packageName == "com.a" && userId == 10
        override fun removeTasks(packageNames: List<String>, userId: Int) = packageNames.size
    }
    private val helper = Thread { RootHost.serve(helperIn, fromHelper, uid = 0, ops = ops); fromHelper.close() }.apply { isDaemon = true; start() }

    @After
    fun tearDown() {
        gate.countDown()
        toHelper.close()
    }

    private fun link(onClosed: () -> Unit = {}): RootLink {
        assertEquals(RootLink.Greeting.Helper(0), RootLink.greeting(appIn))
        return RootLink(appIn, toHelper) { onClosed() }
    }

    @Test
    fun `commands, long answers and arguments go through whole`() = runBlocking {
        val l = link()
        assertEquals("0\nls -la 'мой файл'\necho/5000", l.exec("ls -la 'мой файл'\necho", 5_000))
        assertEquals(150_002, l.exec("big", 1_000)!!.length)
        assertEquals(true, l.deleteCache("com.a", 10))
        assertEquals(false, l.deleteCache("com.a", 0))
        assertEquals(2, l.removeTasks(listOf("com.a", "com.b"), 0))
        assertEquals(0, l.removeTasks(emptyList(), 0))
    }

    @Test
    fun `a slow command does not hold up the others, answers find their question`() = runBlocking {
        val l = link()
        val slow = async(Dispatchers.IO) { l.exec("slow", 60_000) }
        withTimeout(5_000) {
            val many = (1..50).map { async(Dispatchers.IO) { it to l.exec("c$it", 1) } }.awaitAll()
            many.forEach { (i, out) -> assertEquals("0\nc$i/1", out) }
        }
        assertFalse(slow.isCompleted)
        gate.countDown()
        assertEquals("0\nslow done", slow.await())
    }

    @Test
    fun `an error in the helper is an answer, not the end`() = runBlocking {
        val l = link()
        assertTrue(l.exec("throw", 1)!!.startsWith("-1\n"))
        assertEquals("0\nok/1", l.exec("ok", 1))
    }

    @Test
    fun `when the helper dies everyone waiting hears it`() = runBlocking {
        val closed = CountDownLatch(1)
        val l = link { closed.countDown() }
        val waiting = async(Dispatchers.IO) { l.exec("slow", 60_000) }
        delay(200)
        fromHelper.close()
        withTimeout(5_000) { assertNull(waiting.await()) }
        assertNull(l.exec("ok", 1))
        assertNull(l.deleteCache("com.a", 10))
        assertTrue(closed.await(5, java.util.concurrent.TimeUnit.SECONDS))
    }

    @Test
    fun `a helper that hangs past its own timeout is given up`() = runBlocking {
        val closed = CountDownLatch(1)
        assertEquals(RootLink.Greeting.Helper(0), RootLink.greeting(appIn))
        val l = RootLink(appIn, toHelper, marginMs = 100) { closed.countDown() }
        withTimeout(5_000) { assertNull(l.exec("slow", 100)) }
        assertTrue(l.isClosed)
        assertEquals(0, closed.count)
    }

    @Test
    fun `the helper ends when the app does`() {
        link()
        toHelper.close()
        helper.join(5_000)
        assertFalse(helper.isAlive)
    }

    @Test
    fun `greeting tells a refusal, a broken helper and noise apart`() {
        fun greet(s: String) = RootLink.greeting(ByteArrayInputStream(s.toByteArray()))
        assertEquals(RootLink.Greeting.Nothing, greet(""))
        assertEquals(RootLink.Greeting.Nothing, greet("Permission denied\n"))
        assertEquals(RootLink.Greeting.SuOnly, greet("${RootLink.SU_OK}\nClassNotFoundException\n"))
        assertEquals(RootLink.Greeting.Helper(0), greet("WARNING: linker\n${RootLink.SU_OK}\n${RootLink.HELLO} 0\n"))
        assertEquals(RootLink.Greeting.Helper(2000), greet("${RootLink.HELLO} 2000\n"))
        assertEquals(RootLink.Greeting.Nothing, greet("x".repeat(100_000)))
    }

    @Test
    fun `the start command runs the app's own code by its path`() {
        assertEquals(
            "echo ${RootLink.SU_OK}; CLASSPATH='/data/app/it'\\''s/base.apk' exec app_process /system/bin --nice-name=app.mcleaner:root app.mcleaner.privileged.RootMain",
            RootLink.startCommand("/data/app/it's/base.apk"),
        )
    }
}
