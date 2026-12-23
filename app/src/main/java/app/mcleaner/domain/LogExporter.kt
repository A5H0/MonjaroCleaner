package app.mcleaner.domain

import android.os.Build
import android.os.SystemClock
import app.mcleaner.AppContainer
import app.mcleaner.BuildConfig
import app.mcleaner.core.log.L
import app.mcleaner.data.FileLogSink
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * «Выгрузить журнал»: one zip with MCleaner's journal, a device/settings summary and — with Shizuku —
 * the system log and memory/storage snapshots, so a problem can be analysed away from the car.
 */
class LogExporter(private val c: AppContainer, private val sink: FileLogSink) {

    fun fileName(): String = "mcleaner-log-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(Date()) + ".zip"

    suspend fun writeZip(out: OutputStream) = withContext(Dispatchers.IO) {
        L.i("Export", "journal export started")
        sink.flush()
        val extras = if (c.access.isAvailable) {
            (snapshots() + SNAPSHOTS).map { (name, cmd) -> name to c.access.exec(cmd).let { "$ $cmd\n(exit ${it.code})\n${it.out}" } }
        } else {
            listOf("system-logs.txt" to "Neither own root nor Shizuku is available: system log and snapshots are unavailable.")
        }
        ZipOutputStream(out.buffered()).use { zip ->
            fun put(name: String, bytes: ByteArray) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
            put("info.txt", info().toByteArray())
            put("autostart-history.txt", autostartHistory().toByteArray())
            put("cpu-history.txt", cpuHistory().toByteArray())
            put("app-storage.txt", appStorage().toByteArray())
            extras.forEach { (name, text) -> put(name, text.toByteArray()) }
            sink.flush()
            sink.files().forEach { f -> put("journal/${f.name}", f.readBytes()) }
            // The newest «Диагностика» reports, so one export carries them too.
            runCatching {
                File(android.os.Environment.getExternalStorageDirectory(), "MCleaner/diag").listFiles { f -> f.name.endsWith(".txt") }
                    ?.sortedByDescending { it.lastModified() }?.take(5)
            }.getOrNull()?.forEach { f -> runCatching { put("diag/${f.name}", f.readBytes()) } }
        }
        L.i("Export", "journal export done")
    }

    /** No system file picker on the head unit: save into /sdcard/MCleaner/logs. Null without storage access. */
    suspend fun writeToFolder(): String? = withContext(Dispatchers.IO) {
        runCatching {
            val dir = File(android.os.Environment.getExternalStorageDirectory(), "MCleaner/logs").apply { mkdirs() }
            val f = File(dir, fileName())
            f.outputStream().use { writeZip(it) }
            f.path
        }.onFailure { L.w("Export", "save to folder failed", it) }.getOrNull()
    }

    /** «Диагностика → Процессор» history of the last 24 h, with app names next to the codes. */
    private suspend fun cpuHistory(): String {
        val labels = runCatching { c.apps.installedApps().associate { it.packageName to it.label } }.getOrDefault(emptyMap())
        val text = app.mcleaner.core.cpu.CpuHistory.exportText(c.cpuHistory.load()) { code ->
            val key = app.mcleaner.core.cpu.RowKey.decode(code)
            if (key is app.mcleaner.core.cpu.RowKey.App) labels[key.pkg]?.let { "$it ($code)" } ?: code else code
        }
        return "# boot · uptime at the end · interval · busy % per core | % of the whole CPU per row (a:app, p:process, k:kernel, s:system_server)\n" +
            text.ifEmpty { "(no history yet: written every 5 minutes while MCleaner runs in the background)\n" }
    }

    /** Every app's cache and data, biggest cache first: shows what boost leaves (car apps, whitelist). */
    private suspend fun appStorage(): String = runCatching {
        val whitelist = runCatching { c.settings.current().whitelist }.getOrDefault(emptySet())
        val rows = c.apps.storageRows()
        val note = if (rows.all { it.cacheBytes == null }) "No usage access: system sizes are unavailable.\n" else ""
        note + app.mcleaner.core.junk.AppStorageReport.exportText(rows, whitelist)
    }.getOrElse { "Could not read app storage: ${it.message}" }

    /** MCleaner's own record of how apps started in the last boots (the system log does not keep it). */
    private suspend fun autostartHistory(): String = buildString {
        val list = c.autostart.history()
        if (list.isEmpty()) appendLine("No boots recorded yet (needs the full mode, about 2 min after MCleaner starts with the unit).")
        list.forEach { r ->
            appendLine("Boot ${r.boot ?: "?"} · ${Date(r.wallMs)} · snapshot at ${r.uptimeMs / 1000} s uptime · MCleaner via ${r.selfTrigger ?: "user"} · log covered boot: ${r.coversBoot}")
            r.reasons.toSortedMap().forEach { (pkg, reason) -> appendLine("  $pkg: ${app.mcleaner.core.autostart.AutostartHistory.key(reason)}") }
            appendLine()
        }
    }

    private suspend fun info(): String {
        val s = runCatching { c.settings.current() }.getOrNull()
        val ui = c.ui
        return buildString {
            appendLine("MCleaner ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
            appendLine("Exported: ${Date()}")
            appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE}), board ${Build.BOARD}, hardware ${Build.HARDWARE}")
            appendLine("Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT}), build ${Build.DISPLAY}, fingerprint ${Build.FINGERPRINT}")
            appendLine("ABIs: ${Build.SUPPORTED_ABIS.joinToString()}")
            appendLine("Uptime: ${SystemClock.elapsedRealtime() / 60_000} min")
            appendLine("Shizuku: ${c.shizuku.state.value}, own root: ${c.root.state.value}, root worked in ${c.startup.rootBoots.count} start(s) of the unit (2 are enough), remove Shizuku by itself: ${c.settings.current().removeShizuku ?: "not asked"}, may it go: ${c.shizukuRemover.verdict()}")
            appendLine("Boot count: ${c.startup.bootCount()}, last self-start in boot ${c.startup.lastStartedBoot} via ${c.startup.lastTrigger}")
            appendLine("Language: ${ui.language}, theme: ${ui.theme.value}")
            appendLine("Usage access: ${c.apps.hasUsageAccess()}, storage: ${c.apps.hasAllFilesAccess()}, install apps: ${c.apps.canInstallApps()}, battery unrestricted: ${c.apps.ignoresBatteryOptimizations()}")
            appendLine()
            appendLine("Settings: $s")
            appendLine()
            appendLine("/proc/meminfo:")
            appendLine(runCatching { File("/proc/meminfo").readLines().take(8).joinToString("\n") }.getOrDefault("-"))
            appendLine()
            appendLine("Journal files: ${sink.files().joinToString { "${it.name} (${it.length()} B)" }}")
        }
    }

    /**
     * The raw system log on the head unit is flooded by ECARX (AppWatcherService logs twice a second), so a plain
     * tail covers ~2 s. Instead: the events that matter over the last [EVENTS_MINUTES] minutes, and a tail without
     * the known noise. The events skip the main buffer: ECARX fills it so fast that reading 30 minutes of it ran
     * past the 60 s shell limit (our own lines are in the journal anyway).
     */
    private fun snapshots(): List<Pair<String, String>> {
        val since = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.ROOT).format(Date(System.currentTimeMillis() - EVENTS_MINUTES * 60_000L))
        return listOf(
            "system-events.txt" to "logcat -d -v threadtime -b system,crash,events -T '$since' 2>&1 | grep -iE '$EVENTS' | tail -c 190000",
            "system-tail.txt" to "logcat -d -v threadtime -t 6000 2>&1 | grep -vE '$NOISE' | tail -c 150000",
        )
    }

    private companion object {
        const val EVENTS_MINUTES = 30

        /** Crashes, ANRs, process starts and deaths, memory pressure, our own components, storage, boot, BT, installs. */
        const val EVENTS = "AndroidRuntime|FATAL|ANR in|am_anr|am_crash|am_kill|am_proc_died|am_low_memory|lowmemorykiller|lmkd|" +
            "ActivityManager: (Start proc|Killing|Force stopping|Process .* has died|Low on memory)|" +
            "mcleaner|shizuku|vold|BOOT_COMPLETED|ACL_CONNECTED|PackageManager|dex2oat|watchdog"

        /** ECARX components that log several times a second. */
        const val NOISE = "AppWatcherService|DisplayUtil|EcarxStatusBarView|SystemUIPlugin|isSensorSupported"

        /** Each output stays under the shell service's 200 000-character limit. */
        val SNAPSHOTS = listOf(
            "crashes.txt" to "logcat -d -b crash -v threadtime 2>&1 | tail -c 100000",
            // Android starting anew by itself: which system thread hung.
            "system-restarts.txt" to app.mcleaner.core.diag.SystemRestarts.COMMAND,
            "meminfo.txt" to "${app.mcleaner.core.parse.DumpsysMeminfoParser.COMMAND} 2>&1 | tail -n 80",
            // Which cores are on, and who loads them (apps, daemons, kernel threads), per core.
            "cpu.txt" to "echo online: \$(cat /sys/devices/system/cpu/online) present: \$(cat /sys/devices/system/cpu/present); dumpsys cpuinfo 2>&1 | head -n 60",
            "diskstats.txt" to "dumpsys diskstats 2>&1 | head -n 40",
            "running.txt" to "dumpsys activity recents 2>&1 | grep -E 'Recent #|realActivity' | head -n 80",
            // «Диагностика → Трафик» is summed on the unit; the raw source lets the summary be checked.
            "traffic.txt" to app.mcleaner.core.net.Traffic.RAW_COMMAND,
            // ECARX log folders: who owns them, how big they are, and what sits in /data/log.
            "log-folders.txt" to app.mcleaner.core.junk.SystemLogFolders.COMMAND,
            // Who writes them: the logger service, its rc file, every logcat and its parent.
            "log-writers.txt" to app.mcleaner.core.junk.SystemLogFolders.WRITERS_COMMAND,
            // The last lines the firmware logger wrote: what fills /data/log.
            "data-log-tail.txt" to app.mcleaner.core.diag.SystemLogger.TAIL_LINES_COMMAND,
            // What apps keep in Android/data, media and obb, and the top of /sdcard: for app-specific junk rules.
            "app-files.txt" to app.mcleaner.core.junk.AppFolders.COMMAND,
            // Whether root is usable (su binaries, daemonsu, manager apps) without running su, and what shell can read in /data/anr, tombstones, dropbox.
            "root.txt" to app.mcleaner.core.diag.RootProbe.COMMAND,
            "props.txt" to "getprop | grep -E 'ro\\.(build|product|hardware|board|vendor)' | head -n 120",
        )
    }
}
