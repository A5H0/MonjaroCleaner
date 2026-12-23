package app.mcleaner.data

import app.mcleaner.core.i18n.Lang
import app.mcleaner.core.i18n.Language
import app.mcleaner.core.i18n.tr
import app.mcleaner.core.log.L
import app.mcleaner.core.log.ShareRoute
import app.mcleaner.domain.LogExporter
import kotlinx.coroutines.runBlocking
import java.io.BufferedOutputStream
import java.io.File
import java.io.OutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.security.SecureRandom
import java.util.concurrent.Executors

/**
 * «Журнал на телефон»: a tiny HTTP server in the local network while the QR dialog is open.
 * Only `GET /<random token>/` (a page) and `/<token>/mcleaner-log.zip` are answered; it stops by itself
 * after [LIFETIME_MS]. Plain HTTP inside the car's own Wi-Fi; the token keeps strangers out.
 */
class LogShareServer(private val payload: Payload, private val cacheDir: File) {
    /** What the link gives: the journal archive or one «Диагностика» report. */
    class Payload(
        val title: String,
        val button: String,
        val about: String,
        val contentType: String,
        val fileName: () -> String,
        val write: suspend (OutputStream) -> Unit,
    )

    constructor(exporter: LogExporter, cacheDir: File) : this(journal(exporter), cacheDir)

    /** [links]: what to show, the first one goes into the QR code. */
    data class Session(val links: List<Pair<app.mcleaner.core.log.NetKind, String>>, val fallback: Boolean, val stopsAtMs: Long) {
        val url: String? get() = links.firstOrNull()?.second
    }

    private var socket: ServerSocket? = null
    private val pool = Executors.newFixedThreadPool(2)

    @Synchronized
    fun start(): Session {
        stop()
        val token = ByteArray(8).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
        val server = ServerSocket(0)
        socket = server
        val port = server.localPort
        val stopsAt = System.currentTimeMillis() + LIFETIME_MS
        // accept() wakes up every 30 s, so the server closes on time even when nobody connects.
        server.soTimeout = 30_000
        Thread({
            while (!server.isClosed) {
                val client = try {
                    server.accept()
                } catch (_: java.net.SocketTimeoutException) {
                    if (System.currentTimeMillis() > stopsAt) { stopIf(server); break }
                    continue
                } catch (_: SocketException) { break }
                if (System.currentTimeMillis() > stopsAt) { runCatching { client.close() }; stopIf(server); break }
                pool.execute { handle(client, token) }
            }
        }, "mcleaner-share").apply { isDaemon = true }.start()
        val picked = ShareRoute.pickAddresses(addresses())
        L.i("Share", "journal server started on port $port: $picked")
        return Session(picked.addresses.map { it.kind to "http://${it.ip}:$port/$token/" }, picked.fallback, stopsAt)
    }

    /** Stops [server] only if it is still the current one (a newer session may have started). */
    @Synchronized
    private fun stopIf(server: ServerSocket) {
        if (socket === server) stop() else runCatching { server.close() }
    }

    @Synchronized
    fun stop() {
        socket?.let { s ->
            runCatching { s.close() }
            L.i("Share", "journal server stopped")
        }
        socket = null
    }

    private fun handle(client: Socket, token: String) {
        client.use { c ->
            runCatching {
                c.soTimeout = 15_000
                val line = ShareRoute.readRequestLine(c.getInputStream().buffered()) ?: return
                val route = ShareRoute.of(line, token)
                val head = line.startsWith("HEAD")
                L.i("Share", "request from ${c.inetAddress.hostAddress}: $route")
                val out = BufferedOutputStream(c.getOutputStream())
                when (route) {
                    ShareRoute.PAGE -> respond(out, 200, "text/html; charset=utf-8", page(payload).toByteArray(), head)
                    ShareRoute.ZIP -> sendZip(out, head)
                    ShareRoute.NOT_ALLOWED -> respond(out, 405, "text/plain", "Method not allowed".toByteArray(), head)
                    ShareRoute.NOT_FOUND -> respond(out, 404, "text/plain", "Not found".toByteArray(), head)
                }
            }.onFailure { L.w("Share", "request failed", it) }
        }
    }

    private fun sendZip(out: OutputStream, head: Boolean) {
        val f = File(cacheDir, "share-" + System.nanoTime() + ".tmp")
        try {
            f.outputStream().use { runBlocking { payload.write(it) } }
            val name = payload.fileName()
            out.write(
                ("HTTP/1.1 200 OK\r\nContent-Type: ${payload.contentType}\r\nContent-Length: ${f.length()}\r\n" +
                    "Content-Disposition: attachment; filename=\"$name\"\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n").toByteArray(),
            )
            if (!head) f.inputStream().use { it.copyTo(out) }
            out.flush()
            L.i("Share", "file sent: ${f.length()} B")
        } finally {
            f.delete()
        }
    }

    private fun respond(out: OutputStream, code: Int, type: String, body: ByteArray, head: Boolean) {
        val status = when (code) { 200 -> "OK"; 404 -> "Not Found"; else -> "Method Not Allowed" }
        out.write("HTTP/1.1 $code $status\r\nContent-Type: $type\r\nContent-Length: ${body.size}\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n".toByteArray())
        if (!head) out.write(body)
        out.flush()
    }

    private fun addresses(): List<Pair<String, String>> = runCatching {
        NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp }.flatMap { ni ->
            ni.inetAddresses.toList().filterIsInstance<Inet4Address>().map { ni.name to it.hostAddress.orEmpty() }
        }
    }.getOrDefault(emptyList())

    companion object {
        const val LIFETIME_MS = 15 * 60_000L

        /** The journal archive, built at download time. */
        fun journal(exporter: LogExporter) = Payload(
            title = tr("MCleaner — журнал", "MCleaner — journal"),
            button = tr("Скачать журнал (zip)", "Download journal (zip)"),
            about = tr(
                "Архив собирается на магнитоле в момент скачивания: журнал MCleaner, сводка об устройстве и настройках, а в полном режиме — системный журнал, память и накопитель.",
                "The archive is made on the head unit when you download it: MCleaner's journal, a device and settings summary and, in the full mode, the system log, memory and storage.",
            ),
            contentType = "application/zip",
            fileName = exporter::fileName,
            write = { exporter.writeZip(it) },
        )

        /** One saved file as it is, for example a «Диагностика» report. */
        fun file(f: File, title: String) = Payload(
            title = title,
            button = tr("Скачать ${f.name}", "Download ${f.name}"),
            about = tr("Отчёт MCleaner, сохранённый на магнитоле.", "MCleaner's report saved on the head unit."),
            contentType = "text/plain; charset=utf-8",
            fileName = { f.name },
            write = { out -> f.inputStream().use { it.copyTo(out) } },
        )

        private fun esc(t: String) = t.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

        /** In the app's language, like the window with the QR code. */
        internal fun page(p: Payload) = """
            <!doctype html><html lang="${Lang.current.name.lowercase()}" dir="${if (Lang.current == Language.AR) "rtl" else "ltr"}"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
            <title>${esc(p.title)}</title>
            <style>body{font-family:system-ui,sans-serif;margin:24px;max-width:560px;color:#1b1b1f;background:#f6f6fa}
            a.b{display:block;text-align:center;background:#1565c0;color:#fff;padding:16px;border-radius:12px;text-decoration:none;font-size:18px;margin:24px 0}
            p{color:#444;line-height:1.45}</style></head><body>
            <h1>${esc(p.title)}</h1>
            <p>${esc(p.about)}</p>
            <a class="b" href="${ShareRoute.ZIP_NAME}">${esc(p.button)}</a>
            <p>${esc(tr("Ссылка работает, пока на магнитоле открыто окно с QR-кодом, и не дольше 15 минут.", "The link works while the QR code window is open on the head unit, for 15 minutes at most."))}</p>
            </body></html>
        """.trimIndent()
    }
}
