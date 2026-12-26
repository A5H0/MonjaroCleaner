package app.mcleaner.ui.overview

import android.widget.Toast
import androidx.lifecycle.ViewModel
import app.mcleaner.core.i18n.tr
import app.mcleaner.core.log.L
import kotlinx.coroutines.CancellationException
import androidx.lifecycle.viewModelScope
import app.mcleaner.AppContainer
import app.mcleaner.core.history.BoostSource
import app.mcleaner.core.model.AppInfo
import app.mcleaner.core.policy.BoostPolicy
import app.mcleaner.data.SystemStats
import app.mcleaner.domain.BoostReport
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class OverviewUi(
    val topApps: List<AppInfo> = emptyList(),
    val topCache: List<AppInfo> = emptyList(),
    /** Every app with its memory, cache and average CPU: rows of the overview table. */
    val apps: List<AppInfo> = emptyList(),
    /** «Процессор» list: label → share of the whole processor. Null until loaded. */
    val cpu: app.mcleaner.data.CpuPicture? = null,
    val cpuLabels: Map<String, String> = emptyMap(),
    val loaded: Boolean = false,
    val candidates: Int = 0,
    /** Full mode: running apps «Ускорить» would stop, biggest first. */
    val toStop: List<AppInfo> = emptyList(),
    /** Full mode: running apps it leaves alone, and why. */
    val kept: List<Pair<AppInfo, app.mcleaner.core.policy.SkipReason>> = emptyList(),
    /** Package kept for others → names of the apps that need it. */
    val neededBy: Map<String, List<String>> = emptyMap(),
    val busyKnown: Boolean = true,
    val boosting: Boolean = false,
    val report: BoostReport? = null,
)

class OverviewViewModel(private val c: AppContainer) : ViewModel() {

    /** Polls every second, only while the screen is visible. */
    val stats: StateFlow<SystemStats?> =
        c.stats.stats().stateIn(viewModelScope, SharingStarted.WhileSubscribed(2_000), null)

    val access = c.access.state

    private val _ui = MutableStateFlow(OverviewUi())
    val ui: StateFlow<OverviewUi> = _ui.asStateFlow()

    init {
        refresh()
        viewModelScope.launch { access.collect { refresh() } }
    }

    private var refreshJob: kotlinx.coroutines.Job? = null
    private var refreshAgain = false

    /** One load at a time: requests during a load (Shizuku state, screen resume) collapse into one more. */
    fun refresh() {
        if (refreshJob?.isActive == true) {
            refreshAgain = true
            return
        }
        refreshAgain = false
        refreshJob = viewModelScope.launch {
            val apps = c.apps.loadApps()
            val ctx = c.boostContext()
            val full = c.access.isAvailable
            val candidates = if (full) {
                BoostPolicy.killCandidates(apps, ctx).size
            } else {
                BoostPolicy.blindKillCandidates(apps, ctx).size
            }
            val running = if (full) apps.filter { it.isRunning }.sortedByDescending { it.pssKb ?: 0 } else emptyList()
            val toStop = if (ctx.busyKnown) running.filter { BoostPolicy.skipReason(it, ctx) == null } else emptyList()
            val kept = running.mapNotNull { a -> BoostPolicy.skipReason(a, ctx)?.let { a to it } }
            val labels = apps.associate { it.packageName to it.label }
            val neededBy = kept.filter { it.second == app.mcleaner.core.policy.SkipReason.NEEDED }
                .associate { (a, _) -> a.packageName to BoostPolicy.keptUsers(a.packageName, ctx).map { labels[it] ?: it } }
            val top = apps.filter { it.pssKb != null }.sortedByDescending { it.pssKb }.take(TOP)
            val topCache = apps.filter { (it.cacheBytes ?: 0) > 0 }.sortedByDescending { it.cacheBytes }.take(TOP)
            _ui.value = _ui.value.copy(topApps = top, topCache = topCache, apps = apps, candidates = candidates, loaded = true, toStop = toStop, kept = kept, neededBy = neededBy, busyKnown = ctx.busyKnown)
        }.also { job -> job.invokeOnCompletion { if (refreshAgain) viewModelScope.launch { refresh() } } }
    }

    /** Called every few seconds while the «Процессор» list is shown. */
    suspend fun loadCpu() {
        val pic = c.apps.cpuPicture(TOP) ?: return
        val labels = _ui.value.cpuLabels.ifEmpty { c.apps.installedApps().associate { it.packageName to it.label } }
        _ui.value = _ui.value.copy(cpu = pic, cpuLabels = labels)
    }

    fun boost() {
        if (_ui.value.boosting) return
        _ui.value = _ui.value.copy(boosting = true)
        viewModelScope.launch {
            try {
                val report = c.runBoost(BoostSource.MANUAL)
                _ui.value = _ui.value.copy(report = report)
                app.mcleaner.auto.BoostWidget.refresh(c.appContext, report)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Toast.makeText(
                    c.appContext,
                    tr("Не удалось ускорить: ${e.message ?: e.javaClass.simpleName}", "Boost failed: ${e.message ?: e.javaClass.simpleName}"),
                    Toast.LENGTH_LONG,
                ).show()
            } finally {
                _ui.value = _ui.value.copy(boosting = false)
            }
            refresh()
        }
    }

    fun dismissReport() {
        _ui.value = _ui.value.copy(report = null)
    }

    private companion object {
        const val TOP = 8
    }
}
