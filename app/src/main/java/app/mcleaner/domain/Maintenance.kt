package app.mcleaner.domain

import android.content.Context
import android.os.SystemClock
import app.mcleaner.core.log.L
import app.mcleaner.core.maintenance.AppIo
import app.mcleaner.core.maintenance.CompileFailures
import app.mcleaner.core.maintenance.CompileProgress
import app.mcleaner.core.maintenance.CompileStep
import app.mcleaner.core.maintenance.DiskStats
import app.mcleaner.core.maintenance.Dexopt
import app.mcleaner.core.maintenance.EmmcHealth
import app.mcleaner.core.maintenance.EmmcLife
import app.mcleaner.core.maintenance.ReserveState
import app.mcleaner.core.maintenance.SpeedHistory
import app.mcleaner.core.maintenance.SpeedSample
import app.mcleaner.core.maintenance.Storaged
import app.mcleaner.core.maintenance.TrimEvent
import app.mcleaner.core.maintenance.VoldTrimLog
import app.mcleaner.privileged.Privileged
import app.mcleaner.privileged.shellQuote
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

/** One app of a compile run: how it was prepared before and after; [refused]: Android said it cannot be compiled. */
data class CompileOutcome(val packageName: String, val before: String?, val after: String?, val ok: Boolean, val refused: Boolean = false)

data class CompileReport(
    val outcomes: List<CompileOutcome>,
    val optimalBefore: Int,
    val optimalAfter: Int,
    val total: Int,
    /** Free space on /data before minus after: what the compiled code took. */
    val spaceUsedBytes: Long,
    val durationMs: Long,
    val stopped: Boolean,
)

/** `sm fstrim` progress, read from vold's lines in the system log. */
data class TrimProgress(val running: Boolean, val events: List<TrimEvent>, val timedOut: Boolean = false)

data class StorageInfo(
    val disk: DiskStats?,
    val uptimeMs: Long,
    val life: EmmcLife?,
    val reserve: ReserveState?,
    /** Trims vold logged since boot (before our run). */
    val trimsSinceBoot: List<TrimEvent>,
    /** «Last maintenance» from the storage service: when Android last did its own idle maintenance. */
    val systemMaintenance: String?,
    /** Biggest writers over the period storaged keeps (about the last day). */
    val topWriters: List<AppIo>,
    val totalWrittenBytes: Long?,
)

/**
 * «Обслуживание»: compile apps (Android does it only when idle and charging — a head unit rarely is),
 * storage trim with its result, storage info and speed tests.
 */
class Maintenance(private val context: Context, private val privileged: Privileged) {

    private val _compile = MutableStateFlow<CompileProgress?>(null)
    val compile: StateFlow<CompileProgress?> = _compile.asStateFlow()

    private val _trim = MutableStateFlow<TrimProgress?>(null)
    val trim: StateFlow<TrimProgress?> = _trim.asStateFlow()

    private val prefs = context.getSharedPreferences("maintenance", Context.MODE_PRIVATE)
    // Remembered per firmware: a firmware update may bring TRIM support, so it is checked again after one.
    private val _trimUnsupported = MutableStateFlow(prefs.getString(KEY_TRIM_UNSUPPORTED, null) == android.os.Build.FINGERPRINT)

    /** Every partition answered «not supported» on this firmware: the trim is hidden and skipped. */
    val trimUnsupported: StateFlow<Boolean> = _trimUnsupported.asStateFlow()

    /** Only from a trim MCleaner ran and followed to the end, never from a partial log. */
    private fun noteTrim(p: TrimProgress) {
        if (!p.running && !p.timedOut && !_trimUnsupported.value && VoldTrimLog.finishedUnsupported(p.events)) setTrimUnsupported(true)
    }

    private fun setTrimUnsupported(on: Boolean) {
        prefs.edit().putString(KEY_TRIM_UNSUPPORTED, if (on) android.os.Build.FINGERPRINT else null).apply()
        _trimUnsupported.value = on
        L.i("Maintenance", "storage trim unsupported: $on")
    }


    private val historyFile get() = File(context.filesDir, "speed-history.json")

    /** Package → dexopt status; empty without Shizuku. */
    suspend fun dexoptStatus(): Map<String, String> {
        if (!privileged.isAvailable) return emptyMap()
        val r = privileged.exec("dumpsys package dexopt | grep -E '^ +\\[|status='")
        return if (r.ok) Dexopt.parse(r.out) else emptyMap()
    }

    /** Runs [steps] one by one; cancel the calling job to stop after the current app. */
    suspend fun compile(steps: List<CompileStep>): CompileReport {
        _compile.value = CompileProgress(steps)
        try {
            return runCompile(steps)
        } finally {
            _compile.value = null
        }
    }

    private suspend fun runCompile(steps: List<CompileStep>): CompileReport {
        L.i("Maintenance", "compile ${steps.size} app(s): $steps")
        val t0 = SystemClock.elapsedRealtime()
        val before = dexoptStatus()
        val freeBefore = freeData()
        val done = mutableListOf<Pair<String, Boolean>>()
        val refused = mutableSetOf<String>()
        var stopped = false
        try {
            for (s in steps) {
                currentCoroutineContext().ensureActive()
                _compile.value = CompileProgress(steps, done.toMap(), s.packageName, SystemClock.elapsedRealtime())
                val r = privileged.execLong("cmd package compile -m ${s.mode} -f ${shellQuote(s.packageName)}", COMPILE_TIMEOUT_MS)
                val ok = r.ok && "Success" in r.out
                if (!ok) L.w("Maintenance", "compile of ${s.packageName} failed: ${r.code} ${r.out.trim().take(200)}")
                if (CompileFailures.isRefusal(r.code, r.out)) {
                    refused += s.packageName
                    logCompileCause(s.packageName)
                }
                done += s.packageName to ok
            }
            _compile.value = CompileProgress(steps, done.toMap())
        } catch (e: kotlinx.coroutines.CancellationException) {
            stopped = true
            throw e
        } finally {
            if (stopped) L.i("Maintenance", "compile stopped after ${done.size} app(s)")
            // Only compiled (true) and refused (false) apps: a dead Shizuku or a timeout says nothing about the app.
            val results = done.filter { (pkg, ok) -> ok || pkg in refused }.toMap()
            saveFailures(CompileFailures.update(failures(), results, ::updatedAt))
        }
        val after = dexoptStatus()
        val report = CompileReport(
            outcomes = done.map { (pkg, ok) -> CompileOutcome(pkg, before[pkg], after[pkg], ok, refused = pkg in refused) },
            optimalBefore = before.values.count(Dexopt::isOptimal),
            optimalAfter = after.values.count(Dexopt::isOptimal),
            total = after.size,
            spaceUsedBytes = (freeBefore - freeData()).coerceAtLeast(0),
            durationMs = SystemClock.elapsedRealtime() - t0,
            stopped = false,
        )
        L.i("Maintenance", "compile done: $report")
        return report
    }

    /** Apps Android refused to compile on their current install: left out of the plan until they update. */
    fun skippedCompile(): Set<String> = CompileFailures.skipped(failures(), ::updatedAt)

    /** «Попробовать снова». */
    fun forgetCompileFailure(pkg: String) {
        saveFailures(failures() - pkg)
    }

    /** Apps the user rolled back: never compiled again, by hand or weekly, until returned to the list. */
    fun rolledBack(): Set<String> = prefs.getStringSet(KEY_ROLLED_BACK, null).orEmpty().toSet()

    /** «Вернуть в список». */
    fun forgetRollback(pkg: String) {
        prefs.edit().putStringSet(KEY_ROLLED_BACK, rolledBack() - pkg).apply()
        L.i("Maintenance", "rollback of $pkg forgotten")
    }

    /**
     * Back to the light state, the compiled code is deleted. Not `compile --reset`: Android 9 allows it only to
     * root and the system, not to Shizuku.
     */
    suspend fun rollBack(pkg: String): Boolean {
        val r = privileged.execLong("cmd package compile -m ${Dexopt.LIGHT} -f ${shellQuote(pkg)}", COMPILE_TIMEOUT_MS)
        val ok = r.ok && "Success" in r.out
        if (ok) prefs.edit().putStringSet(KEY_ROLLED_BACK, rolledBack() + pkg).apply()
        L.i("Maintenance", "rollback of $pkg: ${if (ok) "done" else "failed ${r.code} ${r.out.trim().take(200)}"}")
        return ok
    }

    private fun failures(): Map<String, Long> = CompileFailures.decode(prefs.getStringSet(KEY_COMPILE_FAILED, null).orEmpty())

    private fun saveFailures(f: Map<String, Long>) {
        prefs.edit().putStringSet(KEY_COMPILE_FAILED, CompileFailures.encode(f)).apply()
    }

    private fun updatedAt(pkg: String): Long? =
        runCatching { context.packageManager.getPackageInfo(pkg, 0).lastUpdateTime }.getOrNull()

    /** «could not be compiled» says nothing more: the reason, if any, is in the system log of installd and dex2oat. */
    private suspend fun logCompileCause(pkg: String) {
        val r = privileged.exec(
            "logcat -d -t 400 -b main,system 2>/dev/null | grep -iE 'dex2oat|installd|dexopt|DexOptimizer' | grep -iE ${shellQuote(pkg)}'|fail|error' | tail -n 15",
        )
        L.w("Maintenance", "compile of $pkg refused; system log: ${r.out.trim().ifEmpty { "nothing about it" }}")
    }

    private fun freeData(): Long =runCatching { android.os.StatFs("/data").availableBytes }.getOrDefault(0L)

    /**
     * `sm fstrim` only starts the trim; vold logs «Starting trim of …», then «Trimmed N bytes on … in M ms»
     * or «Trim failed on …». Follows those lines for up to [TRIM_WAIT_MS].
     */
    suspend fun trimStorage(): TrimProgress {
        if (_trimUnsupported.value) {
            L.i("Maintenance", "fstrim skipped: the storage does not support it")
            return TrimProgress(false, emptyList())
        }
        return followTrim().also(::noteTrim)
    }

    private suspend fun followTrim(): TrimProgress {
        // Read vold's lines from now on (device clock); without a usable time, fall back to counting lines.
        val since = VoldTrimLog.sinceCommand(privileged.exec("date +'%m-%d %H:%M:%S.000'").out)
        val baseline = if (since == null) voldEvents().size else 0
        _trim.value = TrimProgress(running = true, events = emptyList())
        try {
            val started = privileged.execLong("sm fstrim", 60_000).ok
            L.i("Maintenance", "fstrim requested: $started")
            if (!started) return TrimProgress(false, emptyList()).also { _trim.value = it }
            val t0 = SystemClock.elapsedRealtime()
            var stableSince = t0
            var lastCount = 0
            while (true) {
                delay(2_000)
                val events = if (since != null) VoldTrimLog.parse(privileged.exec(since).out) else voldEvents().drop(baseline)
                if (events.size != lastCount) {
                    lastCount = events.size
                    stableSince = SystemClock.elapsedRealtime()
                }
                val starts = events.count { it is TrimEvent.Started }
                val ends = events.count { it !is TrimEvent.Started }
                val now = SystemClock.elapsedRealtime()
                val finished = starts > 0 && ends >= starts && now - stableSince > 4_000
                val timedOut = now - t0 > TRIM_WAIT_MS
                _trim.value = TrimProgress(running = !(finished || timedOut), events = events, timedOut = timedOut && !finished)
                if (finished || timedOut) {
                    L.i("Maintenance", "fstrim result: $events, timed out $timedOut")
                    return _trim.value!!
                }
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) {
                // Left «running», the button would stay disabled until the process dies.
                _trim.value = TrimProgress(false, _trim.value?.events.orEmpty())
                throw e
            }
            L.w("Maintenance", "fstrim follow failed", e)
            return TrimProgress(false, emptyList()).also { _trim.value = it }
        }
    }

    private suspend fun voldEvents(): List<TrimEvent> =
        VoldTrimLog.parse(privileged.exec(VoldTrimLog.BOOT_COMMAND).out)

    suspend fun storageInfo(): StorageInfo = withContext(Dispatchers.IO) {
        val full = privileged.isAvailable
        if (!full) return@withContext StorageInfo(null, SystemClock.elapsedRealtime(), null, null, emptyList(), null, emptyList(), null)
        val disk = privileged.exec("dumpsys diskstats | head -n 20").takeIf { it.ok }?.let { DiskStats.parse(it.out) }
        val probe = privileged.exec(HEALTH_PROBE).out
        L.i("Maintenance", "health probe: ${probe.trim().ifEmpty { "nothing readable" }}")
        val io = Storaged.parse(privileged.exec("dumpsys storaged 2>/dev/null").out)
        val maint = Regex("""(?i)last maintenance:?\s*(.+)""").find(privileged.exec("dumpsys mount 2>/dev/null | grep -i 'maint'").out)?.groupValues?.get(1)?.trim()
        StorageInfo(
            disk = disk,
            uptimeMs = SystemClock.elapsedRealtime(),
            life = EmmcHealth.lifeTimeFromProbe(probe),
            reserve = EmmcHealth.preEolFromProbe(probe),
            trimsSinceBoot = voldEvents(),
            systemMaintenance = maint,
            topWriters = io.take(8),
            totalWrittenBytes = io.sumOf { it.writtenBytes }.takeIf { io.isNotEmpty() },
        )
    }

    fun speedHistory(): List<SpeedSample> = runCatching { SpeedHistory.decode(historyFile.readText()) }.getOrDefault(emptyList())

    /**
     * Write: [TEST_MB] MB into MCleaner's own folder with fsync, then deleted. Read: the biggest APK among
     * [readCandidates] (apps that are not running, so their file is unlikely to be in memory). Only on request.
     */
    suspend fun speedTest(readCandidates: List<File>): SpeedSample? = withContext(Dispatchers.IO) {
        val f = File(context.cacheDir, "speed-test.bin")
        runCatching {
            val buf = ByteArray(1 shl 20) { (it * 31).toByte() }
            val t0 = System.nanoTime()
            FileOutputStream(f).use { out ->
                repeat(TEST_MB) { out.write(buf) }
                out.fd.sync()
            }
            val write = round1(TEST_MB / ((System.nanoTime() - t0) / 1e9))
            f.delete()
            val apk = readCandidates.filter { it.canRead() }.maxByOrNull { it.length() }
            val read = apk?.let { file ->
                val t1 = System.nanoTime()
                var total = 0L
                FileInputStream(file).use { input -> while (true) { val n = input.read(buf); if (n < 0) break; total += n } }
                round1(total / 1048576.0 / ((System.nanoTime() - t1) / 1e9))
            }
            val sample = SpeedSample(System.currentTimeMillis(), write, read)
            app.mcleaner.core.io.DurableFile.write(historyFile, SpeedHistory.encode(SpeedHistory.add(speedHistory(), sample)))
            L.i("Maintenance", "speed test: write $write MB/s, read $read MB/s (${apk?.path}, ${apk?.length()} B)")
            sample
        }.onFailure { L.w("Maintenance", "speed test failed", it) }.also { f.delete() }.getOrNull()
    }

    private fun round1(v: Double) = Math.round(v * 10) / 10.0

    companion object {
        const val TEST_MB = 256
        const val COMPILE_TIMEOUT_MS = 10 * 60_000L
        const val TRIM_WAIT_MS = 180_000L
        private const val KEY_TRIM_UNSUPPORTED = "trim_unsupported_firmware"
        private const val KEY_COMPILE_FAILED = "compile_failed"
        private const val KEY_ROLLED_BACK = "compile_rolled_back"

        /** Read speed above this is the page cache, not the storage. */
        const val CACHED_READ_MBPS = 1000.0

        /** eMMC (mmc_host, mmcblk0) and UFS (health_descriptor) wear files; prints only the readable ones. */
        private const val HEALTH_PROBE =
            "for f in /sys/class/mmc_host/*/*/life_time /sys/class/mmc_host/*/*/pre_eol_info " +
                "/sys/block/mmcblk0/device/life_time /sys/block/mmcblk0/device/pre_eol_info " +
                "/sys/devices/platform/*/health_descriptor/life_time_estimation_a /sys/devices/platform/*/health_descriptor/life_time_estimation_b " +
                "/sys/devices/platform/*/health_descriptor/eol_info /sys/devices/platform/soc/*/health_descriptor/life_time_estimation_a " +
                "/sys/devices/platform/soc/*/health_descriptor/life_time_estimation_b /sys/devices/platform/soc/*/health_descriptor/eol_info; " +
                "do [ -r \"\$f\" ] && echo \"\$f: \$(cat \"\$f\" 2>/dev/null)\"; done; true"
    }
}
