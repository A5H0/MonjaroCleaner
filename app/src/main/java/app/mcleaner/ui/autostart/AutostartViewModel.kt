package app.mcleaner.ui.autostart

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.mcleaner.AppContainer
import app.mcleaner.core.autostart.AutostartApp
import app.mcleaner.core.autostart.AutostartPolicy
import app.mcleaner.core.autostart.StartReason
import app.mcleaner.core.i18n.tr
import app.mcleaner.core.log.L
import app.mcleaner.ui.common.SystemScreens
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class AutostartUi(
    val loading: Boolean = true,
    val apps: List<AutostartApp> = emptyList(),
    val reasons: Map<String, StartReason> = emptyMap(),
    val logCoversBoot: Boolean = false,
    val showSystem: Boolean = false,
    val sort: AutostartSort = AutostartSort.NAME,
    val query: String = "",
    /** Package → label, for «открыто: MConfig+». */
    val labels: Map<String, String> = emptyMap(),
    /** How MCleaner itself started in this boot (null: opened by hand). */
    val selfTrigger: String? = null,
    val message: String? = null,
    /** The reasons come from MCleaner's own snapshot of this boot (taken at [recordUptimeMs]), not the live log. */
    val fromRecordUptimeMs: Long? = null,
    /** Earlier boots, newest first (the current one excluded). */
    val history: List<app.mcleaner.core.autostart.BootRecord> = emptyList(),
    /** Accessibility services, notification listeners, launchers, keyboard: the car needs them, never kept stopped. */
    val protected: Map<String, app.mcleaner.core.policy.ProtectReason> = emptyMap(),
    /** Just allowed again: offer «Открыть» so it starts with the next boot. */
    val allowed: AutostartApp? = null,
)

class AutostartViewModel(private val c: AppContainer) : ViewModel() {
    private val _ui = MutableStateFlow(AutostartUi())
    val ui: StateFlow<AutostartUi> = _ui.asStateFlow()
    val settings = c.settings.settings
    val access = c.access.state
    val selfPackage: String = c.appContext.packageName

    // No refresh in init: the screen asks for one when shown (and again when Shizuku comes or goes).

    private var refreshJob: kotlinx.coroutines.Job? = null
    private var refreshAgain = false

    /**
     * One snapshot at a time (each is a full read of the system log); a request during one runs once more after
     * it, so the newest state (after «Запускать при включении») always lands last.
     */
    fun refresh() {
        if (refreshJob?.isActive == true) {
            refreshAgain = true
            return
        }
        refreshAgain = false
        refreshJob = viewModelScope.launch {
            _ui.value = _ui.value.copy(loading = true)
            val snap = c.autostart.snapshot()
            val labels = c.apps.installedApps().associate { it.packageName to it.label }
            val st = c.startup
            val boot = st.bootCount()
            val self = st.lastTrigger.takeIf { st.lastStartedBoot != null && st.lastStartedBoot == boot }
            // While the live log still sees the boot, refresh the saved snapshot; once it does not, show the saved one.
            val stored = if (snap.logCoversBoot) c.autostart.recordBoot(snap) else app.mcleaner.core.autostart.AutostartHistory.forBoot(c.autostart.history(), boot)
            val useStored = !snap.logCoversBoot && stored != null && stored.coversBoot
            val history = c.autostart.history().filter { it.boot != boot }
            val protected = c.carProtection()
            // Read after the last suspension: sort, search and the system toggle changed meanwhile are kept.
            _ui.value = _ui.value.copy(
                loading = false,
                apps = snap.apps,
                reasons = if (useStored) stored!!.reasons else snap.reasons,
                logCoversBoot = snap.logCoversBoot || useStored,
                fromRecordUptimeMs = if (useStored) stored!!.uptimeMs else null,
                labels = labels,
                selfTrigger = self,
                history = history,
                protected = protected,
            )
        }.also { job -> job.invokeOnCompletion { if (refreshAgain) viewModelScope.launch { refresh() } } }
    }

    fun setSort(sort: AutostartSort) {
        _ui.value = _ui.value.copy(sort = sort)
    }

    fun setQuery(q: String) {
        _ui.value = _ui.value.copy(query = q)
    }

    fun setShowSystem(on: Boolean) {
        _ui.value = _ui.value.copy(showSystem = on)
    }

    fun canToggle(app: AutostartApp) = AutostartPolicy.mayKeepStopped(app, selfPackage, _ui.value.protected.keys)

    /** A user app MCleaner leaves running because the car needs it (accessibility, launcher, keyboard). */
    fun protection(app: AutostartApp): app.mcleaner.core.policy.ProtectReason? =
        _ui.value.protected[app.packageName]?.takeIf { AutostartPolicy.canToggle(app, selfPackage) }

    /** Off: keep the app stopped (now, and again after each start of the unit). On: forget it; opening it re-arms. */
    fun setAutostart(app: AutostartApp, on: Boolean) {
        viewModelScope.launch {
            c.settings.setNoAutostart(app.packageName, !on)
            L.i("Autostart", "${app.packageName}: autostart ${if (on) "allowed" else "off"}")
            if (on) {
                _ui.value = _ui.value.copy(allowed = app.takeIf { it.stopped })
                if (!app.stopped) _ui.value = _ui.value.copy(message = tr("${app.label}: запустится при следующем включении", "${app.label}: will start with the next boot"))
            } else {
                val stopped = c.autostart.keepFromStarting(app)
                _ui.value = _ui.value.copy(
                    message = if (stopped) tr("${app.label}: не будет запускаться при включении", "${app.label}: will not start with the unit")
                    else tr("${app.label} сейчас работает — остановлю после следующего включения", "${app.label} is in use now — it will be stopped after the next start"),
                )
            }
            refresh()
        }
    }

    /** Opening clears the stopped mark: the app starts with the unit again. */
    fun open(app: AutostartApp) {
        if (!SystemScreens.openApp(c.appContext, app.packageName)) {
            _ui.value = _ui.value.copy(message = tr("${app.label}: нет экрана для открытия", "${app.label}: no screen to open"))
        }
    }

    fun consumeMessage() {
        _ui.value = _ui.value.copy(message = null)
    }

    fun consumeAllowed() {
        _ui.value = _ui.value.copy(allowed = null)
    }
}
