package app.mcleaner.domain

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import app.mcleaner.core.diag.AppLinks
import app.mcleaner.core.i18n.tr
import app.mcleaner.core.diag.CodeHints
import app.mcleaner.core.diag.DexStrings
import app.mcleaner.core.diag.LogDigest
import app.mcleaner.core.diag.NetSocket
import app.mcleaner.core.diag.NetSockets
import app.mcleaner.core.log.L
import app.mcleaner.core.parse.CpuInfoParser
import app.mcleaner.privileged.Privileged
import app.mcleaner.privileged.shellQuote
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipFile

/** What the diagnosis found, in short, for the screen; everything else is in [file]. */
data class DiagSummary(
    val packageName: String,
    val label: String,
    val version: String,
    val uid: Int,
    val sharedUid: Boolean,
    val system: Boolean,
    /** «pid name — X% · N threads · RSS». */
    val processes: List<String>,
    /** Busiest threads: «tid name — X%». */
    val threads: List<String>,
    /** «address:port STATE × N» seen during sampling. */
    val connections: List<Pair<String, Int>>,
    val listening: List<String>,
    val logLines: Int,
    val logSeconds: Double,
    val logTop: List<Pair<String, Int>>,
    val code: CodeHints?,
    val codeError: String?,
    val uses: List<String>,
    val services: List<String>,
    val clients: List<String>,
    val file: String?,
)

/**
 * «Диагностика» of one app: everything the shell user can see without root — package, processes and threads,
 * sockets (sampled, so short connection attempts show up), its log, addresses and links in its code,
 * services it binds to and who binds to it, its files on /sdcard. Written to /sdcard/MCleaner/diag.
 */
class AppDiagnostics(private val context: Context, private val shell: Privileged) {

    suspend fun run(packageName: String, progress: (String) -> Unit): DiagSummary = withContext(Dispatchers.IO) {
        L.i("Diag", "diagnosis of $packageName started")
        val pm = context.packageManager
        val report = StringBuilder()
        fun section(title: String, body: String) {
            report.append("\n===== ").append(title).append(" =====\n").append(body.trimEnd()).append('\n')
        }
        suspend fun sh(cmd: String): String = shell.exec(cmd).let { if (it.ok) it.out else "(exit ${it.code}) ${it.out}" }

        progress(tr("Пакет", "Package"))
        @Suppress("DEPRECATION")
        val flags = PackageManager.GET_SERVICES or PackageManager.GET_RECEIVERS or PackageManager.GET_PROVIDERS or
            PackageManager.GET_ACTIVITIES or PackageManager.GET_PERMISSIONS or PackageManager.MATCH_DISABLED_COMPONENTS
        val info: PackageInfo = pm.getPackageInfo(packageName, flags)
        val ai: ApplicationInfo = info.applicationInfo ?: error("no ApplicationInfo")
        val label = ai.loadLabel(pm).toString()
        val system = ai.flags and ApplicationInfo.FLAG_SYSTEM != 0
        val updated = ai.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP != 0
        @Suppress("DEPRECATION")
        val sameUid = pm.getPackagesForUid(ai.uid)?.toList().orEmpty()
        section(tr("Пакет", "Package"), buildString {
            appendLine("$label ($packageName) ${info.versionName} / ${info.longVersionCode}")
            appendLine("uid ${ai.uid}" + if (sameUid.size > 1) tr(" общий с: ${sameUid - packageName}", " shared with: ${sameUid - packageName}") else "")
            info.sharedUserId?.let { appendLine("sharedUserId $it") }
            appendLine(tr("системное: $system, обновлено: $updated, включено: ${ai.enabled}", "system: $system, updated: $updated, enabled: ${ai.enabled}"))
            appendLine("apk: ${ai.sourceDir}" + (ai.splitSourceDirs?.joinToString(prefix = " + ") ?: ""))
            appendLine(tr("данные: ${ai.dataDir}", "data: ${ai.dataDir}"))
            appendLine(tr("установлено: ${Date(info.firstInstallTime)}, обновлено: ${Date(info.lastUpdateTime)}", "installed: ${Date(info.firstInstallTime)}, updated: ${Date(info.lastUpdateTime)}"))
            appendLine(tr("установщик: ", "installer: ") + runCatching { pm.getInstallerPackageName(packageName) }.getOrNull())
            appendLine()
            appendLine(tr("Разрешения:", "Permissions:"))
            info.requestedPermissions?.forEachIndexed { i, p ->
                val granted = (info.requestedPermissionsFlags?.getOrNull(i) ?: 0) and PackageInfo.REQUESTED_PERMISSION_GRANTED != 0
                appendLine("  ${if (granted) "+" else "-"} $p")
            }
            appendLine(tr("Службы: ", "Services: ") + info.services.orEmpty().joinToString { it.name + if (it.exported) " (exported)" else "" })
            appendLine(tr("Приёмники: ", "Receivers: ") + info.receivers.orEmpty().joinToString { it.name })
            appendLine(tr("Провайдеры: ", "Providers: ") + info.providers.orEmpty().joinToString { "${it.name} [${it.authority}]" })
            appendLine(tr("Экраны: ", "Activities: ") + info.activities.orEmpty().size)
        })
        section("dumpsys package", sh("dumpsys package ${shellQuote(packageName)} | head -n 400"))

        progress(tr("Процессы", "Processes"))
        val pidNames = CpuInfoParser.pidMappings(sh(CpuInfoParser.PIDS_COMMAND))
        // The «android» package runs as the process «system» (system_server).
        val processName = if (packageName == "android") "system" else packageName
        val pids = pidNames.filterValues { it == processName || it.startsWith("$processName:") }
        val cpuinfo = sh("dumpsys cpuinfo")
        val cpuLines = cpuinfo.lineSequence().filter { l -> pids.keys.any { Regex("""\s$it/""").containsMatchIn(l) } }.toList()
        val processes = ArrayList<String>()
        val threads = ArrayList<Pair<String, Double>>()
        val proc = StringBuilder()
        for ((pid, name) in pids) {
            val status = sh("cat /proc/$pid/status 2>/dev/null")
            val rss = Regex("""VmRSS:\s+(\d+) kB""").find(status)?.groupValues?.get(1)?.toLongOrNull()
            val count = Regex("""Threads:\s+(\d+)""").find(status)?.groupValues?.get(1)
            val pct = cpuLines.firstOrNull { Regex("""\s$pid/""").containsMatchIn(it) }?.trim()?.substringBefore('%')?.trimStart('+', '-')
            processes += "$pid $name — ${pct ?: "0"}%" + tr(" (на ядро) · потоков ${count ?: "?"} · ${rss?.let { "${it / 1024} МБ" } ?: "?"}", " (per core) · ${count ?: "?"} threads · ${rss?.let { "${it / 1024} MB" } ?: "?"}")
            val t = sh("ps -T -p $pid -o TID,PCPU,STAT,CMD")
            proc.append("--- pid $pid $name\n").append(status.lineSequence().take(40).joinToString("\n")).append("\n").append(t).append("\n")
            t.lineSequence().drop(1).forEach { line ->
                val p = line.trim().split(Regex("\\s+"), limit = 4)
                if (p.size == 4) p[1].toDoubleOrNull()?.let { threads += "${p[0]} ${p[3]}" to it }
            }
        }
        section(tr("Процессы", "Processes"), (if (pids.isEmpty()) tr("Сейчас не запущено.", "Not running now.") + "\n" else "") + proc + "\ncpuinfo:\n" + cpuLines.joinToString("\n"))

        progress(tr("Сеть", "Network"))
        val samples = ArrayList<NetSocket>()
        var all: List<NetSocket> = emptyList()
        var failed = 0
        val started = System.currentTimeMillis()
        repeat(SAMPLES) { i ->
            val r = shell.exec(NetSockets.command(ai.uid))
            if (r.ok) samples += NetSockets.parseAll(r.out).filter { it.uid == ai.uid } else failed++
            if (i < SAMPLES - 1) delay(SAMPLE_GAP_MS)
        }
        val sampledSec = (System.currentTimeMillis() - started) / 1000
        if (failed > 0) L.w("Diag", "socket sample failed $failed of $SAMPLES time(s)")
        shell.exec(NetSockets.LISTENING_COMMAND).takeIf { it.ok }?.let { all = NetSockets.parseAll(it.out) }
        val connections = NetSockets.remotes(samples)
        val listening = samples.filter { it.state == "LISTEN" }.map { "${it.proto} ${it.local}:${it.localPort}" }.distinct()
        section(tr("Сеть", "Network"), buildString {
            appendLine(tr("Срезов: ${SAMPLES - failed} из $SAMPLES за $sampledSec с. Сокеты uid ${ai.uid}", "Samples: ${SAMPLES - failed} of $SAMPLES in $sampledSec s. Sockets of uid ${ai.uid}") + if (sameUid.size > 1) tr(" (uid общий, сокеты могут быть чужими)", " (shared uid, the sockets may be of another app)") else "")
            connections.forEach { (k, n) -> appendLine("  $k × $n") }
            if (connections.isEmpty() && failed < SAMPLES) appendLine(tr("  соединений не видно (неудачная попытка к закрытому порту длится доли миллисекунды и в срез не попадает)", "  no connections seen (a failed try at a closed port lasts a fraction of a millisecond and escapes the samples)"))
            appendLine(tr("Слушает: ", "Listens: ") + listening.ifEmpty { listOf("—") }.joinToString())
            appendLine()
            appendLine(tr("Все слушающие порты системы (кто мог бы принять соединение):", "All listening ports of the system (who could take a connection):"))
            all.filter { it.state == "LISTEN" }.distinctBy { it.proto + it.local + it.localPort }
                .forEach { appendLine("  ${it.proto} ${it.local}:${it.localPort} uid ${it.uid}") }
            appendLine()
            appendLine("DNS: " + sh("getprop net.dns1; getprop net.dns2").lines().filter { it.isNotBlank() }.joinToString())
            appendLine(sh("cat /proc/net/xt_qtaguid/stats 2>/dev/null | awk '\$4==${ai.uid}' | head -n 40"))
        })

        progress(tr("Журнал", "Log"))
        val logs = pids.keys.associateWith { pid -> sh("logcat -d -b main,system,crash --pid=$pid -t 2000 2>/dev/null | tail -c 180000") }
        val digest = LogDigest.of(logs.values.joinToString("\n"))
        section(tr("Журнал", "Log"), buildString {
            appendLine(tr("${digest.lines} строк за ${digest.seconds} с", "${digest.lines} lines in ${digest.seconds} s"))
            appendLine(tr("Теги:", "Tags:")); digest.tags.forEach { (t, n) -> appendLine("  $t × $n") }
            appendLine(tr("Сообщения:", "Messages:")); digest.messages.forEach { (t, n) -> appendLine("  $t × $n") }
            appendLine(tr("Потоки (tid × строк): ", "Threads (tid × lines): ") + digest.threads.entries.sortedByDescending { it.value }.take(30).joinToString { "${it.key}×${it.value}" })
            appendLine()
            logs.forEach { (pid, text) ->
                appendLine(tr("Последние строки pid $pid:", "Last lines of pid $pid:"))
                appendLine(text.lineSequence().toList().takeLast(300).joinToString("\n"))
            }
        })

        progress(tr("Код приложения", "App code"))
        @Suppress("DEPRECATION")
        val installed = pm.getInstalledApplications(0).map { it.packageName }.toSet()
        var codeError: String? = null
        val code = runCatching {
            // One dex at a time, read into an array of its exact size: a multidex app has millions of strings.
            val parts = ArrayList<CodeHints>()
            val rt = Runtime.getRuntime()
            (listOf(ai.sourceDir) + ai.splitSourceDirs.orEmpty()).forEach { path ->
                ZipFile(path).use { zip ->
                    zip.entries().asSequence().filter { it.name.matches(Regex("""classes\d*\.dex""")) }.forEach { e ->
                        val free = rt.maxMemory() - (rt.totalMemory() - rt.freeMemory())
                        if (e.size !in 1..MAX_DEX_BYTES || e.size * 3 > free) {
                            L.w("Diag", "skip ${e.name}: ${e.size} bytes, free heap $free")
                            return@forEach
                        }
                        val bytes = ByteArray(e.size.toInt())
                        java.io.DataInputStream(zip.getInputStream(e)).use { it.readFully(bytes) }
                        parts += CodeHints.find(DexStrings.read(bytes), installed, packageName)
                    }
                }
            }
            if (parts.isEmpty()) codeError = tr("в apk нет кода (dex): он вынесен в oat/odex или слишком велик", "no code (dex) in the apk: moved to oat/odex or too large")
            CodeHints.merge(parts)
        }.onFailure { codeError = it.message ?: it.javaClass.simpleName }.getOrNull()
        section(tr("Код", "Code"), buildString {
            codeError?.let { appendLine(tr("Не прочитан: $it", "Not read: $it")) }
            code?.let { h ->
                appendLine(tr("Адреса:", "Addresses:")); h.addresses.forEach { appendLine("  $it") }
                appendLine(tr("Ссылки:", "Links:")); h.links.forEach { appendLine("  $it") }
                appendLine(tr("Сеть в текстах:", "Network in texts:")); h.network.forEach { appendLine("  $it") }
                appendLine(tr("Другие приложения в коде:", "Other apps in the code:")); h.packages.forEach { appendLine("  $it") }
            }
        })

        progress(tr("Связи", "Links"))
        val q = shellQuote(packageName)
        val procDump = sh("dumpsys activity processes $q")
        val svcDump = sh("dumpsys activity services $q")
        val uses = AppLinks.uses(procDump, packageName)
        val services = AppLinks.services(svcDump)
        val clients = AppLinks.clients(svcDump, packageName)
        section(tr("Связи", "Links"), buildString {
            appendLine(tr("Пользуется (службы и провайдеры других приложений):", "Uses (services and providers of other apps):")); uses.forEach { appendLine("  $it") }
            appendLine(tr("Его работающие службы:", "Its running services:")); services.forEach { appendLine("  $it") }
            appendLine(tr("От него зависят (привязаны к его службам):", "Depend on it (bound to its services):")); clients.forEach { appendLine("  $it") }
        })
        section("dumpsys activity processes", procDump)
        section("dumpsys activity services", svcDump)
        section("dumpsys activity providers", sh("dumpsys activity providers $q | head -n 200"))
        section(tr("Будильники, задачи, блокировки сна", "Alarms, jobs, wake locks"), sh(
            "dumpsys alarm | grep -i -A2 $q | head -n 60; echo; dumpsys jobscheduler $q | head -n 80; echo; dumpsys power | grep -i $q | head -n 30",
        ))
        section(tr("Свойства и настройки", "Properties and settings"), sh(
            "getprop | grep -i ${shellQuote(packageName.substringAfterLast('.'))} | head -n 30; " +
                "for n in global secure system; do settings list \$n | grep -i ${shellQuote(packageName.substringAfterLast('.'))}; done | head -n 30",
        ))

        progress(tr("Файлы", "Files"))
        val ext = "/sdcard/Android/data/$packageName"
        section(tr("Файлы", "Files"), sh(
            "{ ls -la ${shellQuote(ext)} /sdcard/$q 2>&1 | head -n 60; echo; " +
                "find /sdcard -maxdepth 3 -iname ${shellQuote("*" + packageName.substringAfterLast('.') + "*")} 2>/dev/null | head -n 30; echo; " +
                "find ${shellQuote(ext)} /sdcard/$q -maxdepth 4 -type f -size -16k \\( -name '*.txt' -o -name '*.json' -o -name '*.xml' -o -name '*.conf' -o -name '*.cfg' -o -name '*.ini' -o -name '*.properties' -o -name '*.log' \\) 2>/dev/null | head -n 20 | " +
                "while IFS= read -r f; do echo \"--- \$f\"; head -c 8192 \"\$f\"; echo; done; } | head -c 150000",
        ))

        val file = runCatching {
            val dir = File(android.os.Environment.getExternalStorageDirectory(), "MCleaner/diag").apply { mkdirs() }
            val f = File(dir, "$packageName-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(Date()) + ".txt")
            f.writeText(tr("MCleaner — диагностика", "MCleaner — diagnostics of") + " $packageName, ${Date()}\n" + report)
            DiagReports.prune(packageName, f.name)
            f.path
        }.onFailure { L.w("Diag", "report not saved", it) }.getOrNull()
        L.i("Diag", "diagnosis of $packageName done: ${connections.size} endpoint(s), ${digest.lines} log line(s), file=$file")

        DiagSummary(
            packageName, label, "${info.versionName}", ai.uid, sameUid.size > 1, system, processes,
            threads.filter { it.second > 0 }.sortedByDescending { it.second }.take(8).map { (n, p) -> "$n — $p%" },
            connections, listening, digest.lines, digest.seconds, digest.messages.take(6),
            code, codeError, uses, services, clients, file,
        )
    }

    private companion object {
        const val SAMPLES = 20
        const val SAMPLE_GAP_MS = 250L
        const val MAX_DEX_BYTES = 32L * 1024 * 1024
    }
}
