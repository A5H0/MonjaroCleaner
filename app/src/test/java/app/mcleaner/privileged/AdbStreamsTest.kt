package app.mcleaner.privileged

import dadb.AdbShellStream
import dadb.AdbStream
import dadb.Dadb
import dadb.ID_EXIT
import dadb.ID_STDERR
import dadb.ID_STDIN
import dadb.ID_STDOUT
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AdbStreamsTest {
    private val incoming = Buffer()
    private val sent = Buffer()
    private val stream = AdbShellStream(object : AdbStream {
        override val source = incoming
        override val sink = sent
        override fun close() {}
    })

    private fun packet(id: Int, vararg bytes: Byte) {
        incoming.writeByte(id).writeIntLe(bytes.size).write(bytes)
    }

    @Test
    fun `stdout comes through byte for byte, stderr and the exit code do not`() {
        packet(ID_STDOUT, 0, -1, 10)
        packet(ID_STDERR, 'x'.code.toByte())
        packet(ID_STDOUT)
        packet(ID_STDOUT, 13)
        packet(ID_EXIT, 0)
        assertEquals(listOf<Byte>(0, -1, 10, 13), ShellInput(stream).readBytes().toList())
    }

    @Test
    fun `stdin is sent as packets and closing ends the connection`() {
        var closed = false
        val connection = object : Dadb {
            override fun open(destination: String): AdbStream = error("not here")
            override fun supportsFeature(feature: String) = false
            override fun close() { closed = true }
        }
        ShellOutput(stream, connection).use { it.write(byteArrayOf(9, 0, -1, 9), 1, 2) }
        assertEquals(ID_STDIN, sent.readByte().toInt())
        assertEquals(2, sent.readIntLe())
        assertEquals(listOf<Byte>(0, -1), sent.readByteArray().toList())
        assertTrue(closed)
    }
}
