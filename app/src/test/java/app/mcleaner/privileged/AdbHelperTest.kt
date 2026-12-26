package app.mcleaner.privileged

import app.mcleaner.core.access.AdbState
import app.mcleaner.core.adb.AdbStart
import app.mcleaner.core.adb.AdbStartResult
import dadb.Dadb
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.DataInputStream
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/** The real ADB library against a small stand-in for adbd, with the real helper loop behind it. */
class AdbHelperTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val adbd = FakeAdbd()

    private val access = AdbPrivileged(
        scope, known = { true }, setKnown = {}, now = { System.nanoTime() / 1_000_000 }, pause = { 50L }, sdk = 28,
        open = AdbHelper(
            "/a.apk",
            probe = { wait ->
                try {
                    Dadb.create("127.0.0.1", adbd.port, null, 1_000, wait).use { if ("mcleaner-ok" in it.shell("echo mcleaner-ok").output) AdbStartResult.Started else AdbStartResult.Failed("") }
                } catch (e: Exception) {
                    AdbStart.fromError(e)
                }
            },
            lasting = { Dadb.create("127.0.0.1", adbd.port, null, 1_000) },
        )::open,
    )

    @After
    fun tearDown() {
        scope.cancel()
        adbd.close()
    }

    private suspend fun ready() = withTimeout(10_000) { access.state.first { it.ready } }

    @Test
    fun `commands, also many at once and with long answers, go through one connection`() = runBlocking {
        access.refresh()
        assertEquals(AdbState.ROOT, ready())
        withTimeout(20_000) {
            (1..60).map { n -> async(Dispatchers.IO) { assertEquals("did c$n", access.exec("c$n").out) } }.awaitAll()
            assertEquals(300_000, access.exec("big").out.length)
            assertEquals("did " + "я".repeat(60_000), access.exec("я".repeat(60_000)).out)
        }
        assertTrue(access.deleteCache("com.a", 0))
        assertEquals(1, adbd.helpers.size)
    }

    @Test
    fun `adbd restarting is survived`() = runBlocking {
        access.refresh()
        ready()
        adbd.dropConnections()
        withTimeout(10_000) { while (adbd.helpers.size < 2 || !access.isAvailable) delay(10) }
        assertEquals("did x", access.exec("x").out)
    }

    @Test
    fun `no answer to the key is told from ADB being off`() = runBlocking {
        adbd.mute = true
        val helper = AdbHelper("/a.apk", probe = { AdbStart.fromError(runCatching { Dadb.create("127.0.0.1", adbd.port, null, 500, 200).use { it.shell("x") } }.exceptionOrNull()!!) }, lasting = { error("not reached") })
        assertEquals(AdbOpen.NotAuthorized, helper.open(200))
        adbd.close()
        assertEquals(AdbOpen.NoNetworkAdb, helper.open(200))
    }
}

/** Just enough of adbd: the handshake without keys, `shell,v2` streams, and [RootHost] for the helper's start command. */
private class FakeAdbd : AutoCloseable {
    private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    private val sockets = CopyOnWriteArrayList<Socket>()
    val port: Int get() = server.localPort
    val helpers = CopyOnWriteArrayList<Int>()

    @Volatile
    var mute = false

    init {
        thread(isDaemon = true) {
            while (true) {
                val s = try { server.accept() } catch (_: Exception) { break }
                sockets += s
                thread(isDaemon = true) { runCatching { serve(s) } }
            }
        }
    }

    fun dropConnections() = sockets.forEach { runCatching { it.close() } }

    override fun close() {
        server.close()
        dropConnections()
    }

    private fun command(s: String) = ByteBuffer.wrap(s.toByteArray()).order(ByteOrder.LITTLE_ENDIAN).int

    private fun serve(s: Socket) {
        val input = DataInputStream(s.getInputStream().buffered())
        val out = s.getOutputStream()
        val stdin = HashMap<Int, PipedOutputStream>()
        val rest = HashMap<Int, ByteArray>()
        while (true) {
            val h = ByteArray(24).also(input::readFully)
            val b = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN)
            val cmd = b.int
            val client = b.int
            val mine = b.int
            val data = ByteArray(b.int).also(input::readFully)
            when (cmd) {
                command("CNXN") -> if (!mute) send(out, "CNXN", 0x01000000, 4096, "device::ro.product.name=x;features=shell_v2,cmd".toByteArray())
                command("OPEN") -> {
                    send(out, "OKAY", client, client, ByteArray(0))
                    val what = String(data).trimEnd('\u0000').removePrefix("shell,v2,raw:")
                    if (what.startsWith("echo ")) {
                        shell(out, client, 1, (what.removePrefix("echo ") + "\n").toByteArray())
                        shell(out, client, 3, byteArrayOf(0))
                        send(out, "CLSE", client, client, ByteArray(0))
                    } else {
                        helpers += client
                        val pipe = PipedOutputStream()
                        stdin[client] = pipe
                        val helperIn = PipedInputStream(pipe, 1 shl 20)
                        thread(isDaemon = true) {
                            RootHost.serve(helperIn, object : OutputStream() {
                                override fun write(x: Int) = write(byteArrayOf(x.toByte()), 0, 1)
                                // Pieces of 4 KB, as a device sends them.
                                override fun write(x: ByteArray, off: Int, len: Int) {
                                    for (at in off until off + len step 4000) shell(out, client, 1, x.copyOfRange(at, minOf(at + 4000, off + len)))
                                }
                            }, 0, ops)
                        }
                    }
                }
                command("WRTE") -> {
                    send(out, "OKAY", client, client, ByteArray(0))
                    var buf = (rest[client] ?: ByteArray(0)) + data
                    while (buf.size >= 5) {
                        val len = ByteBuffer.wrap(buf, 1, 4).order(ByteOrder.LITTLE_ENDIAN).int
                        if (buf.size < 5 + len) break
                        if (buf[0].toInt() == 0) stdin.getValue(client).run { write(buf, 5, len); flush() }
                        buf = buf.copyOfRange(5 + len, buf.size)
                    }
                    rest[client] = buf
                }
                command("CLSE") -> if (mine != 0) stdin.remove(client)?.close()
            }
        }
    }

    private val ops = object : RootOps {
        override fun exec(command: String, timeoutMs: Long) = when {
            command.startsWith("id -u; ls") -> "0\n0\n/storage/emulated/0/Android/data\npackage:/a\nservices-ok"
            command == "big" -> "0\n" + "b".repeat(300_000)
            else -> "0\ndid $command"
        }
        override fun deleteCache(packageName: String, userId: Int) = true
        override fun removeTasks(packageNames: List<String>, userId: Int) = 1
    }

    private fun shell(out: OutputStream, id: Int, kind: Int, payload: ByteArray) =
        send(out, "WRTE", id, id, ByteBuffer.allocate(5 + payload.size).order(ByteOrder.LITTLE_ENDIAN).put(kind.toByte()).putInt(payload.size).put(payload).array())

    private fun send(out: OutputStream, cmd: String, a: Int, b: Int, data: ByteArray) = synchronized(out) {
        val c = command(cmd)
        out.write(ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN).putInt(c).putInt(a).putInt(b).putInt(data.size).putInt(data.sumOf { it.toInt() and 0xFF }).putInt(c.inv()).array())
        out.write(data)
        out.flush()
    }
}
