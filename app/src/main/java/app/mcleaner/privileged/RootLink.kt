package app.mcleaner.privileged

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/** What the root helper does; the same operations as [ShellUserService] offers under Shizuku. */
interface RootOps {
    /** "<exitCode>\n<stdout+stderr>" */
    fun exec(command: String, timeoutMs: Long): String
    fun deleteCache(packageName: String, userId: Int): Boolean
    fun removeTasks(packageNames: List<String>, userId: Int): Int
}

/**
 * MCleaner's end of the pipe to its root helper ([RootMain]), started once by the root manager: requests go to its
 * stdin, answers come from its stdout. One root shell instead of one per command keeps the manager from announcing
 * each of them, and a pipe between two processes is not reachable for other apps, unlike a socket or an exported
 * service. Answers may come in any order. Every call returns null once the helper is gone.
 */
class RootLink(input: InputStream, private val rawOut: OutputStream, private val marginMs: Long = 15_000, private val onClosed: (RootLink) -> Unit) {
    private val out = DataOutputStream(rawOut.buffered())
    private val ids = AtomicInteger()
    private val waiting = ConcurrentHashMap<Int, CompletableDeferred<String?>>()

    @Volatile
    private var closed = false
    val isClosed: Boolean get() = closed

    init {
        Thread({
            try {
                val data = DataInputStream(input.buffered())
                while (true) {
                    val id = data.readInt()
                    val answer = data.readText()
                    waiting.remove(id)?.complete(answer)
                }
            } catch (_: IOException) {
                // The helper is gone.
            } finally {
                close()
            }
        }, "root-link").apply { isDaemon = true }.start()
    }

    suspend fun exec(command: String, timeoutMs: Long): String? = call(OP_EXEC, timeoutMs, timeoutMs.toString(), command)

    suspend fun deleteCache(packageName: String, userId: Int): Boolean? =
        call(OP_DELETE_CACHE, BINDER_CALL_MS, userId.toString(), packageName)?.toBooleanStrictOrNull()

    suspend fun removeTasks(packageNames: List<String>, userId: Int): Int? =
        call(OP_REMOVE_TASKS, BINDER_CALL_MS, userId.toString(), *packageNames.toTypedArray())?.toIntOrNull()

    /** The helper keeps [timeoutMs] itself. If it is silent well past that, it hangs: nobody may wait for it for good. */
    private suspend fun call(op: Int, timeoutMs: Long, vararg args: String): String? {
        val id = ids.incrementAndGet()
        val answer = CompletableDeferred<String?>()
        waiting[id] = answer
        try {
            // After the registration: close() either finds this call waiting or is seen here.
            if (closed) return null
            withContext(Dispatchers.IO) {
                synchronized(out) {
                    out.writeInt(id)
                    out.writeByte(op)
                    out.writeInt(args.size)
                    args.forEach { out.writeText(it) }
                    out.flush()
                }
            }
            withTimeoutOrNull(timeoutMs + marginMs) { answer.join() } ?: close() // completes [answer] with null
            return answer.await()
        } catch (_: IOException) {
            close()
            return null
        } finally {
            waiting.remove(id)
        }
    }

    /** Closing its stdin ends the helper. */
    fun close() {
        synchronized(this) {
            if (closed) return
            closed = true
        }
        runCatching { rawOut.close() }
        waiting.values.forEach { it.complete(null) }
        onClosed(this)
    }

    sealed interface Greeting {
        /** No root: refused, or no answer to the root manager's question. */
        data object Nothing : Greeting

        /** Root was given, the helper did not come up. */
        data object SuOnly : Greeting
        data class Helper(val uid: Int) : Greeting
    }

    companion object {
        const val SU_OK = "mcleaner-su-ok"
        const val HELLO = "mcleaner-root-1"
        private const val BINDER_CALL_MS = 60_000L
        private const val MAX_GREETING = 16 * 1024

        internal const val OP_EXEC = 1
        internal const val OP_DELETE_CACHE = 2
        internal const val OP_REMOVE_TASKS = 3

        /** What the root shell runs: our own APK's code in a bare Android runtime, as Shizuku runs its user service. */
        fun startCommand(apk: String): String =
            "echo $SU_OK; CLASSPATH=${shellQuote(apk)} exec app_process /system/bin --nice-name=app.mcleaner:root app.mcleaner.privileged.RootMain"

        /** Reads up to the helper's hello line, byte by byte: what follows it belongs to [RootLink]. */
        fun greeting(input: InputStream): Greeting {
            var suOk = false
            val line = StringBuilder()
            for (n in 0 until MAX_GREETING) {
                val b = try { input.read() } catch (_: IOException) { -1 }
                if (b < 0) break
                if (b != '\n'.code) {
                    line.append(b.toChar())
                    continue
                }
                val text = line.toString().trim()
                line.clear()
                if (text == SU_OK) suOk = true
                if (text.startsWith("$HELLO ")) text.removePrefix("$HELLO ").toIntOrNull()?.let { return Greeting.Helper(it) }
            }
            return if (suOk) Greeting.SuOnly else Greeting.Nothing
        }
    }
}

/** The helper's end. */
object RootHost {
    /** Serves until the app closes its end or dies. */
    fun serve(input: InputStream, output: OutputStream, uid: Int, ops: RootOps) {
        val pool = Executors.newCachedThreadPool { r -> Thread(r, "root-op").apply { isDaemon = true } }
        val out = DataOutputStream(output.buffered())
        out.write("\n${RootLink.HELLO} $uid\n".toByteArray())
        out.flush()
        val data = DataInputStream(input.buffered())
        try {
            while (true) {
                val id = data.readInt()
                val op = data.readByte().toInt()
                val args = List(data.readInt()) { data.readText() }
                pool.execute {
                    val answer = answer(op, args, ops)
                    runCatching {
                        synchronized(out) {
                            out.writeInt(id)
                            out.writeText(answer)
                            out.flush()
                        }
                    }
                }
            }
        } catch (_: IOException) {
            // The app is gone.
        } finally {
            pool.shutdownNow()
        }
    }

    private fun answer(op: Int, args: List<String>, ops: RootOps): String = try {
        when (op) {
            RootLink.OP_EXEC -> ops.exec(args[1], args[0].toLong())
            RootLink.OP_DELETE_CACHE -> ops.deleteCache(args[1], args[0].toInt()).toString()
            RootLink.OP_REMOVE_TASKS -> ops.removeTasks(args.drop(1), args[0].toInt()).toString()
            else -> "-1\nunknown operation $op"
        }
    } catch (t: Throwable) {
        "-1\n${t.javaClass.simpleName}: ${t.message}"
    }
}

/** Not writeUTF: that one ends at 64 KB. */
private fun DataOutputStream.writeText(text: String) {
    val bytes = text.toByteArray()
    writeInt(bytes.size)
    write(bytes)
}

private const val MAX_TEXT = 16 * 1024 * 1024

private fun DataInputStream.readText(): String {
    val size = readInt()
    if (size !in 0..MAX_TEXT) throw EOFException("bad frame of $size bytes")
    return String(ByteArray(size).also { readFully(it) })
}
