package app.mcleaner.privileged

import app.mcleaner.core.adb.AdbStart
import app.mcleaner.core.adb.AdbStartResult
import app.mcleaner.core.log.L
import dadb.AdbShellPacket
import dadb.AdbShellStream
import dadb.Dadb
import dadb.ID_STDIN
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** Opens the lasting connection for [AdbPrivileged]; [probe] and [lasting] are those of [AdbAutostart]. */
class AdbHelper(
    private val apk: String,
    private val probe: suspend (Int) -> AdbStartResult,
    private val lasting: () -> Dadb,
) {
    constructor(adb: AdbAutostart, apk: String) : this(apk, adb::probe, adb::lasting)

    /**
     * First a short connection with a time limit, which waits for «Разрешить отладку»; then the lasting one. That one
     * has no read limit (it may be silent for hours), and dadb cannot stop its handshake, so it gets its own thread.
     */
    suspend fun open(waitMs: Int): AdbOpen = withContext(Dispatchers.IO) {
        when (val r = probe(waitMs)) {
            AdbStartResult.Started -> connect()
            else -> failure(r)
        }
    }

    private suspend fun connect(): AdbOpen {
        val door = try {
            lasting()
        } catch (e: Exception) {
            return failure(AdbStart.fromError(e))
        }
        val opened = CompletableDeferred<AdbShellStream>()
        Thread({
            try {
                val stream = door.openShell(AdbPrivileged.startCommand(apk))
                if (!opened.complete(stream)) door.close() // given up meanwhile
            } catch (t: Throwable) {
                opened.completeExceptionally(t)
            }
        }, "adb-open").apply { isDaemon = true }.start()
        val stream = try {
            withTimeoutOrNull(HANDSHAKE_MS) { opened.await() }
        } catch (e: Exception) {
            runCatching { door.close() }
            return failure(AdbStart.fromError(e))
        }
        if (stream == null) {
            // Allowed without «Всегда разрешать»: adbd asks about every connection.
            opened.cancel()
            if (!opened.isCancelled) runCatching { door.close() } // it came at the last moment
            return AdbOpen.NotAuthorized
        }
        return AdbOpen.Opened(ShellInput(stream), ShellOutput(stream, door))
    }

    private fun failure(r: AdbStartResult): AdbOpen = when (r) {
        AdbStartResult.NoNetworkAdb -> AdbOpen.NoNetworkAdb
        AdbStartResult.NotAuthorized -> AdbOpen.NotAuthorized
        is AdbStartResult.Failed -> AdbOpen.Failed(r.details)
        AdbStartResult.Started -> AdbOpen.Failed("")
    }

    private companion object {
        const val HANDSHAKE_MS = 10_000L
    }
}

/** What the helper prints. Its stderr only goes to the journal, a little of it. */
internal class ShellInput(private val stream: AdbShellStream) : InputStream() {
    private var data = ByteArray(0)
    private var at = 0
    private var ended = false
    private var noted = 0

    /** False at the end. */
    private fun fill(): Boolean {
        while (at >= data.size) {
            if (ended) return false
            val p = try {
                stream.read()
            } catch (e: IOException) {
                throw e
            } catch (e: RuntimeException) {
                throw IOException(e) // dadb's checks of a broken stream
            }
            when (p) {
                is AdbShellPacket.StdOut -> { data = p.payload; at = 0 }
                is AdbShellPacket.StdError -> if (noted < 500) {
                    val text = String(p.payload).trim().take(500 - noted)
                    noted += text.length + 1
                    if (text.isNotEmpty()) L.w("Adb", "helper: $text")
                }
                is AdbShellPacket.Exit -> ended = true
            }
        }
        return true
    }

    override fun read(): Int = if (fill()) data[at++].toInt() and 0xFF else -1

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        if (!fill()) return -1
        val n = minOf(len, data.size - at)
        data.copyInto(b, off, at, at + n)
        at += n
        return n
    }
}

/** The helper's stdin; closing it ends the whole connection. */
internal class ShellOutput(private val stream: AdbShellStream, private val connection: Dadb) : OutputStream() {
    override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

    override fun write(b: ByteArray, off: Int, len: Int) {
        if (len == 0) return
        try {
            stream.write(ID_STDIN, b.copyOfRange(off, off + len))
        } catch (e: RuntimeException) {
            throw IOException(e)
        }
    }

    override fun close() {
        // Only the connection: a goodbye written to a dead adbd would block.
        runCatching { connection.close() }
    }
}
