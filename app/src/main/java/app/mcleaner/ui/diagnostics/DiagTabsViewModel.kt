package app.mcleaner.ui.diagnostics

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.mcleaner.AppContainer
import app.mcleaner.core.cpu.CoreSummary
import app.mcleaner.core.cpu.CpuHistory
import app.mcleaner.core.cpu.CpuPeriod
import app.mcleaner.core.cpu.CpuRow
import app.mcleaner.core.cpu.CpuSummaryRow
import app.mcleaner.core.cpu.RowKey
import app.mcleaner.core.cpu.ThreadLoad
import app.mcleaner.core.diag.CrashGroup
import app.mcleaner.core.log.L
import app.mcleaner.core.net.TrafficPeriod
import app.mcleaner.core.net.TrafficTotals
import app.mcleaner.core.policy.LowMemoryGate
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

enum class DiagTab { APPS, CPU, TRAFFIC, CRASHES, SYSLOG }

enum class CpuMode { LIVE, HOUR, SINCE_BOOT, DAY }

data class CpuTabState(
    val mode: CpuMode = CpuMode.LIVE,
    val rows: List<CpuRow> = emptyList(),
    val history: List<CpuSummaryRow> = emptyList(),
    val cores: List<Double> = emptyList(),
    val coreSummary: List<CoreSummary> = emptyList(),
    val freqsMhz: List<Int?> = emptyList(),
    val selected: RowKey? = null,
    val threads: List<ThreadLoad> = emptyList(),
    val appCores: List<Double> = emptyList(),
    /** Live: no second reading yet. History: still loading the file. */
    val waiting: Boolean = true,
    /** The background service is off, so no history is being collected. */
    val historyOff: Boolean = false,
    /** Live readings keep failing: say so instead of «Измеряю…» forever. */
    val failed: Boolean = false,
    /** Minutes of history in the shown window: less than the period right after install. */
    val historyMinutes: Long = 0,
)

data class TrafficTabState(
    val period: TrafficPeriod = TrafficPeriod.TODAY,
    val totals: List<TrafficTotals>? = null,
    val loading: Boolean = false,
    val selectedUid: Int? = null,
)

data class CrashTabState(
    val groups: List<CrashGroup>? = null,
    val loading: Boolean = false,
    val selected: CrashGroup? = null,
    val text: String? = null,
)

/** «Логи системы»: [lines] of the last check, null before the first one; [service] null until read. */
data class SysLogTabState(
    val running: Boolean = false,
    val lines: List<String>? = null,
    val service: app.mcleaner.core.diag.ServiceState? = null,
    val switching: Boolean = false,
    /** Rotated pieces that «Удалить старые файлы журнала» would remove; null until read. */
    val oldPiecesKb: Long? = null,
    val deleting: Boolean = false,
    /** Result of the last deletion, shown under the button. */
    val deleteResult: String? = null,
) {
    val busy: Boolean get() = running || switching || deleting
}

/**
 * The CPU, traffic and crashes tabs of «Диагностика». The work is in [app.mcleaner.domain.CpuMeter],
 * [app.mcleaner.domain.TrafficReader] and [app.mcleaner.domain.CrashReader]; this only schedules and holds state.
 */
class DiagTabsViewModel(private val c: AppContainer) : ViewModel() {
    private val _tab = MutableStateFlow(DiagTab.APPS)
    val tab: StateFlow<DiagTab> = _tab.asStateFlow()
    private val _cpu = MutableStateFlow(CpuTabState())
    val cpu: StateFlow<CpuTabState> = _cpu.asStateFlow()
    private val _traffic = MutableStateFlow(TrafficTabState())
    val traffic: StateFlow<TrafficTabState> = _traffic.asStateFlow()
    private val _crashes = MutableStateFlow(CrashTabState())
    val crashes: StateFlow<CrashTabState> = _crashes.asStateFlow()
    private val _syslog = MutableStateFlow(SysLogTabState())
    val syslog: StateFlow<SysLogTabState> = _syslog.asStateFlow()

    val packagesForUid: (Int) -> List<String> get() = c.traffic.packagesForUid

    private val meter = c.newCpuMeter()
    private var visible = false
    private var liveJob: Job? = null
    private var crashTextJob: Job? = null

    fun screenVisible(v: Boolean) {
        visible = v
        syncLive()
    }

    fun setTab(t: DiagTab) {
        _tab.value = t
        when (t) {
            DiagTab.TRAFFIC -> if (_traffic.value.totals == null) refreshTraffic()
            DiagTab.CRASHES -> if (_crashes.value.groups == null) refreshCrashes()
            DiagTab.CPU -> if (_cpu.value.mode != CpuMode.LIVE) loadHistory(_cpu.value.mode)
            DiagTab.APPS, DiagTab.SYSLOG -> Unit
        }
        syncLive()
    }

    fun setCpuMode(m: CpuMode) {
        _cpu.update { it.copy(mode = m, waiting = true, rows = emptyList(), history = emptyList(), threads = emptyList(), appCores = emptyList()) }
        if (m != CpuMode.LIVE) loadHistory(m)
        syncLive()
    }

    fun selectCpu(key: RowKey?) = _cpu.update { it.copy(selected = key, threads = emptyList(), appCores = emptyList()) }

    /** The live loop runs only while the CPU tab is on screen in «Сейчас». */
    private fun syncLive() {
        val want = visible && _tab.value == DiagTab.CPU && _cpu.value.mode == CpuMode.LIVE
        if (want == (liveJob?.isActive == true)) return
        liveJob?.cancel()
        liveJob = null
        if (!want) {
            L.i("Diag", "cpu live stopped")
            return
        }
        L.i("Diag", "cpu live started")
        meter.reset()
        _cpu.update { it.copy(waiting = true) }
        liveJob = viewModelScope.launch {
            while (isActive) {
                val st = _cpu.value
                val pids = (st.selected as? RowKey.App)?.let { key -> st.rows.firstOrNull { it.key == key }?.pids }.orEmpty()
                val s = try {
                    meter.sample(pids)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e // tab switched mid-reading: not a failure
                } catch (e: Exception) {
                    L.w("Diag", "cpu live failed", e)
                    null
                }
                if (s == null) {
                    val failed = meter.failures >= FAILED_AFTER
                    if (failed != _cpu.value.failed) _cpu.update { it.copy(failed = failed) }
                } else {
                    val freqs = if (_cpu.value.freqsMhz.isEmpty()) meter.maxFreqsMhz(s.cores.size) else _cpu.value.freqsMhz
                    _cpu.update { it.copy(rows = s.rows, cores = s.cores, threads = s.threads, appCores = s.appCores, freqsMhz = freqs, waiting = false, failed = false) }
                }
                delay(LIVE_INTERVAL_MS)
            }
        }
    }

    private fun loadHistory(m: CpuMode) {
        val period = when (m) {
            CpuMode.HOUR -> CpuPeriod.HOUR
            CpuMode.SINCE_BOOT -> CpuPeriod.SINCE_BOOT
            CpuMode.DAY -> CpuPeriod.DAY
            CpuMode.LIVE -> return
        }
        viewModelScope.launch {
            val s = c.settings.current()
            val window = CpuHistory.window(c.cpuHistory.load(), period, c.startup.bootCount())
            if (_cpu.value.mode != m) return@launch
            _cpu.update {
                it.copy(
                    history = CpuHistory.summary(window),
                    coreSummary = CpuHistory.cores(window),
                    historyMinutes = window.sumOf { w -> w.durationMs } / 60_000,
                    historyOff = !LowMemoryGate.serviceNeeded(s.autoBoost, s.lowMemoryAlert, s.keepRunning),
                    waiting = false,
                )
            }
        }
    }

    fun setTrafficPeriod(p: TrafficPeriod) = _traffic.update { it.copy(period = p, selectedUid = null) }

    fun selectTraffic(uid: Int?) = _traffic.update { it.copy(selectedUid = uid) }

    fun refreshTraffic() {
        if (_traffic.value.loading) return
        _traffic.update { it.copy(loading = true) }
        viewModelScope.launch {
            val totals = runCatching { c.traffic.read(System.currentTimeMillis()) }.getOrNull()
            _traffic.update { it.copy(totals = totals ?: it.totals, loading = false) }
        }
    }

    fun refreshCrashes() {
        if (_crashes.value.loading) return
        _crashes.update { it.copy(loading = true) }
        viewModelScope.launch {
            val groups = runCatching { c.crashes.groups() }.getOrNull()
            _crashes.update { st ->
                val selected = st.selected?.let { old -> groups?.firstOrNull { it.name == old.name && it.kind == old.kind } }
                st.copy(groups = groups ?: st.groups, loading = false, selected = selected, text = if (selected == null) null else st.text)
            }
        }
    }

    fun selectCrash(g: CrashGroup?) {
        _crashes.update { it.copy(selected = g, text = null) }
        crashTextJob?.cancel()
        if (g == null) return
        crashTextJob = viewModelScope.launch {
            val text = runCatching { c.crashes.text(g.last) }.getOrNull()
            _crashes.update { if (it.selected == g) it.copy(text = text ?: "") else it }
        }
    }

    /** About 15 s: two readings 10 s apart and the stop test, which starts the service again. */
    fun checkSystemLog() {
        if (_syslog.value.busy) return
        _syslog.update { it.copy(running = true, deleteResult = null) }
        viewModelScope.launch {
            val lines = try {
                app.mcleaner.domain.SystemLoggerCheck.summary(c.systemLogger.run())
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                L.w("SysLog", "check failed", e)
                listOf(app.mcleaner.core.i18n.tr("Проверка не удалась: ${e.message}", "Check failed: ${e.message}"))
            }
            _syslog.update { it.copy(running = false, lines = lines) }
            refreshSystemLogState()
        }
    }

    /** The user's «запись выключена», which MCleaner repeats after every start of the unit. */
    val systemLogOff: StateFlow<Boolean> = c.settings.settings.map { it.systemLogOff }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    /** Called when the tab appears (Shizuku is ready by then). A failed read keeps what was shown. */
    fun refreshSystemLogState() {
        viewModelScope.launch {
            val status = runCatching { c.systemLogger.status() }.getOrNull()
            val state = status?.let { app.mcleaner.core.diag.SystemLogger.stateOf(it.service) } ?: app.mcleaner.core.diag.ServiceState.UNKNOWN
            _syslog.update { it.copy(service = state, oldPiecesKb = status?.oldPiecesKb ?: it.oldPiecesKb) }
        }
    }

    /** The user's choice is saved first: the worker after the next start follows it even if this command fails. */
    fun setSystemLog(on: Boolean) {
        if (_syslog.value.busy) return
        _syslog.update { it.copy(switching = true) }
        viewModelScope.launch {
            val state = try {
                c.settings.setSystemLogOff(!on)
                c.systemLogger.setLogging(on)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                L.w("SysLog", "switch failed", e)
                app.mcleaner.core.diag.ServiceState.UNKNOWN
            } finally {
                _syslog.update { it.copy(switching = false) }
            }
            _syslog.update { it.copy(service = state) }
        }
    }

    /** «Удалить старые файлы журнала»: the rotated pieces only; the current file stays. One state update at the end. */
    fun deleteOldLogs() {
        if (_syslog.value.busy) return
        _syslog.update { it.copy(deleting = true, deleteResult = null) }
        viewModelScope.launch {
            val r = try {
                c.systemLogger.deleteOldPieces()
            } catch (e: kotlinx.coroutines.CancellationException) {
                _syslog.update { it.copy(deleting = false) }
                throw e
            } catch (e: Exception) {
                L.w("SysLog", "old pieces delete failed", e)
                app.mcleaner.core.diag.CleanResult(-1, null, null, emptyList())
            }
            _syslog.update {
                it.copy(
                    deleting = false,
                    deleteResult = app.mcleaner.domain.SystemLoggerCheck.cleanText(r),
                    // Unknown after a failure: hide the button until the next status read instead of showing the old size.
                    oldPiecesKb = if (r.code == 0) r.leftKb else null,
                )
            }
            if (r.code != 0) refreshSystemLogState()
        }
    }

    override fun onCleared() {
        liveJob?.cancel()
        super.onCleared()
    }

    private companion object {
        const val LIVE_INTERVAL_MS = 4_000L
        const val FAILED_AFTER = 2
    }
}
