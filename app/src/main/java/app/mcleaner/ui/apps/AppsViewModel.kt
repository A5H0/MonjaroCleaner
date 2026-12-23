package app.mcleaner.ui.apps

import app.mcleaner.core.i18n.tr
import app.mcleaner.core.log.L
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.mcleaner.AppContainer
import app.mcleaner.core.apk.SavedApk
import app.mcleaner.core.apk.UninstallPolicy
import app.mcleaner.core.apk.UninstallVerdict
import app.mcleaner.core.junk.ProtectedCache
import app.mcleaner.core.model.AppInfo
import app.mcleaner.core.policy.BoostPolicy
import app.mcleaner.privileged.shellQuote
import app.mcleaner.ui.common.Formatters
import app.mcleaner.ui.common.SystemScreens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

enum class AppSort { NAME, MEMORY, CPU, CACHE }

data class CacheStuck(val packageName: String, val label: String, val bytes: Long, val pageOpened: Boolean)

data class AppsUi(
    val loading: Boolean = true,
    val apps: List<AppInfo> = emptyList(),
    val sort: AppSort = AppSort.CPU,
    val onlyRunning: Boolean = false,
    /** «Без системных»: only apps the user installed. */
    val hideSystem: Boolean = false,
    /** Search by app name or package; blank = everything. */
    val query: String = "",
    val message: String? = null,
    /** Launchers and the keyboard: never frozen. Null until loaded, and then nothing may be frozen. */
    val freezeProtected: Set<String>? = null,
    /** «Кэш» did not help: the system kept the internal cache. Shown as an explanation dialog. */
    val cacheStuck: CacheStuck? = null,
    /** Just unfrozen: the screen offers «Открыть». */
    val unfrozen: AppInfo? = null,
    /** Packages with an action running now: their buttons are off, so a double tap does not run it twice. */
    val busy: Set<String> = emptySet(),
    /** One-shot: the screen opens this app's system page (the ViewModel holds no Activity) and reports back. */
    val openDetails: String? = null,
    /**
     * What «Удалить» must never touch (accessibility services, notification listeners, live wallpaper, launchers,
     * keyboard). Null until loaded, and then nothing may be uninstalled.
     */
    val uninstallProtected: Set<String>? = null,
    /** One-shot: the screen opens the system uninstall dialog for this package (basic mode) and reports back. */
    val uninstallFor: String? = null,
) {
    val visible: List<AppInfo>
        get() = apps
            .filter { !onlyRunning || it.isRunning }
            .filter { !hideSystem || !it.isSystem }
            .filter { a -> query.isBlank() || query.trim().let { q -> a.label.contains(q, ignoreCase = true) || a.packageName.contains(q, ignoreCase = true) } }
            .sortedWith(
                when (sort) {
                    AppSort.NAME -> compareBy<AppInfo> { it.label.lowercase() }.thenBy { it.packageName }
                    AppSort.MEMORY -> compareByDescending<AppInfo> { it.pssKb ?: -1L }.thenByDescending { it.cacheBytes ?: -1L }
                    AppSort.CPU -> compareByDescending<AppInfo> { it.cpuPercent ?: -1.0 }.thenByDescending { it.pssKb ?: -1L }
                    AppSort.CACHE -> compareByDescending<AppInfo> { it.cacheBytes ?: -1L }.thenByDescending { it.pssKb ?: -1L }
                },
            )
}

/** A file in «Сохранённые APK»; [version] and [packageName] read from a plain APK when possible. */
data class SavedApkRow(val apk: SavedApk, val version: String?, val packageName: String?, val installedSystem: Boolean = false)

/** «Сохранённые APK»: [noAccess] = MCleaner cannot read the shared folder; [note] = the result of the last action. */
data class SavedApksUi(
    val loading: Boolean = true,
    val rows: List<SavedApkRow> = emptyList(),
    val noAccess: Boolean = false,
    val working: Boolean = false,
    val note: String? = null,
) {
    val totalBytes: Long get() = rows.sumOf { it.apk.bytes }
}

/** «Диагностика» of one app: [step] while running, then [result] or [error]. */
data class DiagState(
    val label: String,
    val step: String? = null,
    val result: app.mcleaner.domain.DiagSummary? = null,
    val error: String? = null,
    val packageName: String = "",
    /** This app's saved reports, newest first. */
    val reports: List<app.mcleaner.domain.DiagReports.Report> = emptyList(),
)

class AppsViewModel(private val c: AppContainer) : ViewModel() {
    private val _diag = MutableStateFlow<DiagState?>(null)
    val diag: kotlinx.coroutines.flow.StateFlow<DiagState?> = _diag

    private var diagJob: kotlinx.coroutines.Job? = null

    /** Opens the app card; nothing runs until «Запустить диагностику». */
    fun diagnose(app: AppInfo) {
        if (_diag.value?.step != null) return
        val pkg = app.packageName
        _diag.value = DiagState(app.label, packageName = pkg)
        viewModelScope.launch { loadReports(pkg) }
    }

    /**
     * Counts diagnosis runs; closing the card counts too. A run that was cancelled while blocked (the code scan does not
     * check for cancellation) must not touch a card opened after it, even for the same app.
     */
    private var diagRun = 0

    /** «Запустить диагностику» in the open card. */
    fun runDiagnosis() {
        val d = _diag.value ?: return
        if (d.step != null) return
        val pkg = d.packageName
        val run = ++diagRun
        _diag.value = d.copy(step = tr("Начинаю", "Starting"), result = null, error = null)
        diagJob = viewModelScope.launch {
            var result: app.mcleaner.domain.DiagSummary? = null
            var error: String? = null
            try {
                result = kotlinx.coroutines.withTimeout(DIAG_TIMEOUT_MS) {
                    c.diagnostics.run(pkg) { s -> if (diagRun == run) updateDiag(pkg) { it.copy(step = s) } }
                }
            } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
                L.w("Diag", "diagnosis timed out")
                error = tr("не уложилась в 2 минуты — магнитола занята?", "took over 2 minutes — is the head unit busy?")
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                L.w("Diag", "diagnosis failed", e)
                error = e.message ?: e.javaClass.simpleName
            }
            if (diagRun != run) return@launch
            updateDiag(pkg) { it.copy(step = null, result = result, error = error) }
            loadReports(pkg)
            if (diagScreenShown) refreshDiagScreen()
        }
    }

    private fun updateDiag(pkg: String, f: (DiagState) -> DiagState) {
        _diag.value?.takeIf { it.packageName == pkg }?.let { _diag.value = f(it) }
    }

    private suspend fun loadReports(pkg: String) {
        val reports = app.mcleaner.domain.DiagReports.forApp(pkg)
        updateDiag(pkg) { it.copy(reports = reports) }
    }

    private val _reports = MutableStateFlow<List<app.mcleaner.domain.DiagReports.Report>>(emptyList())

    /** The newest saved «Диагностика» reports. */
    val reports: StateFlow<List<app.mcleaner.domain.DiagReports.Report>> = _reports.asStateFlow()

    /** A report opened for reading: the report and its text (null text = could not read). */
    data class OpenReport(val report: app.mcleaner.domain.DiagReports.Report, val text: String?)

    private val _openReport = MutableStateFlow<OpenReport?>(null)
    val openReport: StateFlow<OpenReport?> = _openReport.asStateFlow()

    /** The «Диагностика» screen is on display: its list follows new reports. */
    private var diagScreenShown = false

    fun diagScreenShown(shown: Boolean) {
        diagScreenShown = shown
        if (shown) refreshDiagScreen()
    }

    private var refreshJob: kotlinx.coroutines.Job? = null

    /** The newest refresh wins: an older one still running is dropped, so it cannot bring back a stale list. */
    fun refreshDiagScreen() {
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch { _reports.value = app.mcleaner.domain.DiagReports.list() }
    }

    fun openReport(report: app.mcleaner.domain.DiagReports.Report) {
        viewModelScope.launch { _openReport.value = OpenReport(report, app.mcleaner.domain.DiagReports.read(report)) }
    }

    fun closeReport() {
        _openReport.value = null
    }

    /** Closes the result, or cancels a run still in progress. */
    fun closeDiag() {
        diagRun++
        diagJob?.cancel()
        diagJob = null
        _diag.value = null
    }

    private val _ui = MutableStateFlow(AppsUi())
    val ui: StateFlow<AppsUi> = _ui.asStateFlow()

    val whitelist: StateFlow<Set<String>> =
        c.settings.settings.map { it.whitelist }.stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())

    val access = c.access.state
    val selfPackage: String = c.appContext.packageName

    private val icons = ConcurrentHashMap<String, ImageBitmap>()

    init {
        reload()
    }

    val hasUsageAccess: Boolean get() = c.apps.hasUsageAccess()

    private var loadedAt = 0L
    private var loadJob: kotlinx.coroutines.Job? = null

    private var reloadAgain = false

    /**
     * One load at a time; a request during a load (Shizuku became ready, «Закрыть» finished) is not dropped but
     * runs once more after it, so the list never keeps data from before the change.
     */
    fun reload() {
        if (loadJob?.isActive == true) {
            reloadAgain = true
            return
        }
        reloadAgain = false
        _ui.value = _ui.value.copy(loading = true)
        loadJob = viewModelScope.launch {
            try {
                val apps = c.apps.loadApps()
                val protected = c.apps.freezeProtectedPackages()
                val uninstallProtected = runCatching { c.carProtectedPackages() }.getOrNull()
                _ui.value = _ui.value.copy(apps = apps, freezeProtected = protected, uninstallProtected = uninstallProtected)
                loadedAt = android.os.SystemClock.elapsedRealtime()
            } finally {
                if (!reloadAgain) _ui.value = _ui.value.copy(loading = false)
            }
        }.also { job -> job.invokeOnCompletion { if (reloadAgain) viewModelScope.launch { reload() } } }
    }

    private suspend fun awaitLoads() {
        while (true) {
            val j = loadJob ?: return
            if (!j.isActive && !reloadAgain) return
            j.join()
            kotlinx.coroutines.yield() // let a queued reload start
        }
    }

    private var lastFull: Boolean? = null

    /**
     * The screen is shown, or Shizuku came or went. A mode change reloads (memory and CPU appear or vanish) and
     * drops the full-mode-only filter and sort, which basic mode could not undo; a plain revisit reloads only if stale.
     */
    fun onMode(full: Boolean) {
        val changed = lastFull != null && lastFull != full
        lastFull = full
        if (!full) _ui.value = _ui.value.copy(onlyRunning = false, sort = if (_ui.value.sort == AppSort.CPU) AppSort.MEMORY else _ui.value.sort)
        if (changed) reload() else reloadIfStale()
    }

    /** On return to the screen: skip if the list was loaded a moment ago (first show, quick tab switches). */
    fun reloadIfStale() {
        awaitingUninstall?.let { gone ->
            // Back from the system uninstall dialog: the user may have confirmed or cancelled it.
            awaitingUninstall = null
            viewModelScope.launch {
                var removed = !c.apps.isInstalled(gone.packageName)
                if (!removed) {
                    // The system may finish removing a moment after its window closes.
                    kotlinx.coroutines.delay(UNINSTALL_RECHECK_MS)
                    removed = !c.apps.isInstalled(gone.packageName)
                }
                L.i("Apps", "uninstall ${gone.packageName} via the system dialog: ${if (removed) "removed" else "still installed"}")
                if (removed) _ui.value = _ui.value.copy(message = tr("${gone.label}: удалено", "${gone.label}: uninstalled"))
                awaitLoads()
                reload()
            }
            return
        }
        val waiting = awaitingCache
        if (waiting != null) {
            // Back from the system app page: reload now and see whether the cache went down.
            awaitingCache = null
            viewModelScope.launch {
                awaitLoads()
                reload()
                awaitLoads()
                val after = _ui.value.apps.firstOrNull { it.packageName == waiting.packageName }?.cacheBytes
                L.i("Apps", "cache of ${waiting.packageName}: ${waiting.cacheBytes} -> $after")
                if (app.mcleaner.core.policy.CacheCheck.notCleared(waiting.cacheBytes, after)) {
                    _ui.value = _ui.value.copy(cacheStuck = CacheStuck(waiting.packageName, waiting.label, after ?: 0, pageOpened = true))
                }
            }
            return
        }
        if (loadJob?.isActive == true) return // a load is running: it is fresh
        if (android.os.SystemClock.elapsedRealtime() - loadedAt > STALE_MS) reload()
    }

    fun setSort(sort: AppSort) {
        _ui.value = _ui.value.copy(sort = sort)
    }

    fun setQuery(q: String) {
        _ui.value = _ui.value.copy(query = q)
    }

    fun setOnlyRunning(on: Boolean) {
        _ui.value = _ui.value.copy(onlyRunning = on)
    }

    fun setHideSystem(on: Boolean) {
        _ui.value = _ui.value.copy(hideSystem = on)
    }

    fun consumeMessage() {
        _ui.value = _ui.value.copy(message = null)
    }

    fun canFreeze(app: AppInfo): Boolean {
        val protected = _ui.value.freezeProtected ?: return false
        return BoostPolicy.canFreeze(app, selfPackage, whitelist.value, protected)
    }

    fun canStop(app: AppInfo): Boolean = BoostPolicy.canStopManually(app, selfPackage)

    /** «Закрыть»: running now and allowed to be stopped by hand. */
    fun canClose(app: AppInfo): Boolean = BoostPolicy.canClose(app, selfPackage)

    fun stop(app: AppInfo) = act(app.packageName, tr("${app.label}: закрыто", "${app.label}: closed"), tr("${app.label}: не удалось закрыть", "${app.label}: could not close")) {
        c.access.exec("am force-stop ${shellQuote(app.packageName)}").ok.also { ok ->
            if (ok) c.access.removeTasks(listOf(app.packageName), c.apps.currentUser())
            c.apps.invalidateMemory()
        }
    }

    /**
     * Android 8+ refuses one app's internal cache to non-system callers. Then: clear its external cache
     * and hand over to the system app page ([openSystemPage]) where «Очистить кэш» works.
     */
    /** Set when the system app page was opened for the internal cache: checked when the user comes back. */
    private var awaitingCache: AppInfo? = null

    fun dismissCacheStuck() {
        _ui.value = _ui.value.copy(cacheStuck = null)
    }

    /** Waiting for the screen to open the system page for this app's internal cache. */
    private var pageFor: AppInfo? = null

    /** The Apps screen is on display; set and cleared by the screen. */
    private var screenShown = false

    fun screenShown() {
        screenShown = true
    }

    fun clearCache(app: AppInfo) {
        if (!start(app.packageName)) return
        viewModelScope.launch {
            try {
            ProtectedCache.of(app.packageName)?.let { keep ->
                // deleteCache would also empty its external cache, settings and all (2026-12-23: the launcher's icon layout).
                val r = runCatching { c.cacheCleaner.clearKeeping(app.packageName, c.apps.currentUser()) }.getOrNull()
                L.i("Apps", "clear cache ${app.packageName} keeping ${keep.files}: $r")
                _ui.value = _ui.value.copy(message = KeepingMessage.text(app.label, keep, r, c.access.isAvailable))
                reload()
                return@launch
            }
            val ok = runCatching { c.cacheCleaner.clearOne(app.packageName, c.apps.currentUser()) }.getOrDefault(false)
            L.i("Apps", "clear cache ${app.packageName}: internal ${if (ok) "cleared" else "refused"}")
            if (ok) {
                _ui.value = _ui.value.copy(message = tr("${app.label}: кэш очищен", "${app.label}: cache cleared"))
            } else {
                val ext = c.cacheCleaner.clearExternal(listOf(app.packageName), android.os.Environment.getExternalStorageDirectory().path)
                _ui.value = _ui.value.copy(
                    message = (if (ext.bytes > 0) tr("Внешний кэш очищен (${Formatters.bytes(ext.bytes)}). ", "External cache cleared (${Formatters.bytes(ext.bytes)}). ") else "") +
                        tr("Внутренний — в системной карточке: «Хранилище» → «Очистить кэш»", "Internal cache: Storage → Clear cache in the system page"),
                )
                if (screenShown) {
                    pageFor = app
                    _ui.value = _ui.value.copy(openDetails = app.packageName)
                }
            }
            reload()
            } finally {
                done(app.packageName)
            }
        }
    }

    /** The screen went away before opening the page: do not pop it open on the next visit. */
    fun cancelDetails() {
        screenShown = false
        pendingUninstall?.let { app ->
            // The screen went away before the system uninstall dialog opened: do not pop it up on the next visit.
            pendingUninstall = null
            _ui.value = _ui.value.copy(uninstallFor = null)
            L.i("Apps", "uninstall ${app.packageName}: screen left before the system dialog, not started")
        }
        pageFor = null
        _ui.value = _ui.value.copy(openDetails = null)
    }

    /** The screen opened (or could not open) the system page asked for in [AppsUi.openDetails]. */
    fun detailsOpened(pkg: String, opened: Boolean) {
        _ui.value = _ui.value.copy(openDetails = null)
        val app = pageFor?.takeIf { it.packageName == pkg } ?: return
        pageFor = null
        L.i("Apps", "system app page for $pkg: opened $opened, cache before ${app.cacheBytes}")
        if (opened) awaitingCache = app
        else _ui.value = _ui.value.copy(cacheStuck = CacheStuck(app.packageName, app.label, app.cacheBytes ?: 0, pageOpened = false))
    }

    /** False when an action for [pkg] is already running (a double tap). */
    private fun start(pkg: String): Boolean {
        if (pkg in _ui.value.busy) return false
        _ui.value = _ui.value.copy(busy = _ui.value.busy + pkg)
        return true
    }

    private fun done(pkg: String) {
        _ui.value = _ui.value.copy(busy = _ui.value.busy - pkg)
    }

    fun freeze(app: AppInfo) = act(app.packageName, tr("${app.label}: заморожено", "${app.label}: frozen"), tr("${app.label}: не удалось заморозить", "${app.label}: could not freeze")) {
        // Fresh values, not the cached UI state: the launcher or keyboard may have changed meanwhile.
        c.freezeManager.freeze(app, selfPackage, c.settings.current().whitelist, c.apps.freezeProtectedPackages())
    }

    /** «Разморозить» lifts the freeze only; [open] («Разморозить и открыть») also starts the app. */
    fun unfreeze(app: AppInfo, open: Boolean) {
        if (!start(app.packageName)) return
        viewModelScope.launch {
            val ok = try {
                runCatching { c.freezeManager.unfreeze(app.packageName) }.getOrDefault(false)
            } finally {
                done(app.packageName)
            }
            L.i("Apps", "unfreeze ${app.packageName}: $ok, open $open")
            if (ok) {
                if (open) openApp(app) else _ui.value = _ui.value.copy(unfrozen = app)
                reload()
            } else {
                _ui.value = _ui.value.copy(message = tr("${app.label}: не удалось разморозить", "${app.label}: could not unfreeze"))
            }
        }
    }

    fun openApp(app: AppInfo) {
        if (!SystemScreens.openApp(c.appContext, app.packageName)) {
            _ui.value = _ui.value.copy(message = tr("${app.label} включено, но у него нет экрана для открытия", "${app.label} is enabled but has no screen to open"))
        }
    }

    fun consumeUnfrozen() {
        _ui.value = _ui.value.copy(unfrozen = null)
    }

    fun setWhitelisted(app: AppInfo, on: Boolean) {
        viewModelScope.launch {
            c.settings.setWhitelisted(app.packageName, on)
            L.i("Apps", "whitelist ${if (on) "+" else "-"}${app.packageName}")
            _ui.value = _ui.value.copy(
                message = if (on) tr("${app.label}: в белом списке — «Ускорить» его не тронет", "${app.label}: whitelisted — Boost will not touch it")
                else tr("${app.label}: убрано из белого списка", "${app.label}: removed from the whitelist"),
            )
        }
    }

    suspend fun icon(pkg: String): ImageBitmap? = icons[pkg] ?: withContext(Dispatchers.IO) {
        runCatching {
            c.appContext.packageManager.getApplicationIcon(pkg).toBitmap(96, 96).asImageBitmap()
        }.getOrNull()?.also { icons[pkg] = it }
    }

    private fun act(pkg: String, ok: String, fail: String, block: suspend () -> Boolean) {
        if (!start(pkg)) return
        viewModelScope.launch {
            val success = try {
                runCatching { block() }.onFailure { L.e("Apps", "action failed: $fail", it) }.getOrDefault(false)
            } finally {
                done(pkg)
            }
            L.i("Apps", if (success) ok else fail)
            _ui.value = _ui.value.copy(message = if (success) ok else fail)
            if (success) reload()
        }
    }

    /** «Удалить» in the card is offered only when this allows it; [UninstallVerdict.whitelisted] adds a warning. */
    fun uninstallVerdict(app: AppInfo): UninstallVerdict =
        UninstallPolicy.verdict(app.packageName, app.isSystem, selfPackage, _ui.value.uninstallProtected, whitelist.value)

    /** Basic mode: the screen was asked to open the system uninstall dialog for this app ([AppsUi.uninstallFor]). */
    private var pendingUninstall: AppInfo? = null

    /** Basic mode: the system uninstall dialog is open; its result is read when the user comes back. */
    private var awaitingUninstall: AppInfo? = null

    /**
     * «Удалить» confirmed. Checked again with fresh values (the launcher, keyboard or whitelist may have changed since
     * the card opened). [saveFirst]: the APK is saved before, and a failed save stops the uninstall. Full mode removes
     * the app through Shizuku; basic mode hands over to the system dialog, whose result is read on return.
     */
    fun uninstall(app: AppInfo, saveFirst: Boolean, full: Boolean) {
        val pkg = app.packageName
        if (!full && (pendingUninstall != null || awaitingUninstall != null)) {
            _ui.value = _ui.value.copy(message = tr("Сначала завершите удаление в системном окне", "Finish the uninstall in the system window first"))
            return
        }
        if (!start(pkg)) return
        viewModelScope.launch {
            try {
                val protected = runCatching { c.carProtectedPackages() }.getOrNull()
                val verdict = UninstallPolicy.verdict(pkg, app.isSystem, selfPackage, protected, c.settings.current().whitelist)
                if (!verdict.allowed) {
                    L.w("Apps", "uninstall $pkg refused: ${verdict.block}")
                    _ui.value = _ui.value.copy(message = tr("${app.label}: это приложение удалять нельзя", "${app.label}: this app may not be uninstalled"))
                    return@launch
                }
                if (saveFirst) {
                    val saved = c.apkStore.save(pkg, app.label)
                    if (!saved.ok) {
                        L.w("Apps", "uninstall $pkg stopped: APK not saved (${saved.detail})")
                        _ui.value = _ui.value.copy(message = tr("${app.label}: APK не сохранён (${saved.detail}) — удаление отменено", "${app.label}: APK not saved (${saved.detail}) — uninstall cancelled"))
                        return@launch
                    }
                    L.i("Apps", "saved APK of $pkg before uninstall: ${saved.detail}")
                }
                if (!full) {
                    if (!screenShown || pendingUninstall != null || awaitingUninstall != null) {
                        // Saved while the user went to another tab: a system dialog popping up later would surprise.
                        L.i("Apps", "uninstall $pkg not started: the apps screen is not shown")
                        _ui.value = _ui.value.copy(
                            message = if (saveFirst) tr("${app.label}: APK сохранён, удаление не начато — нажмите «Удалить» ещё раз", "${app.label}: APK saved, uninstall not started — tap Uninstall again")
                            else tr("${app.label}: удаление не начато — нажмите «Удалить» ещё раз", "${app.label}: uninstall not started — tap Uninstall again"),
                        )
                        return@launch
                    }
                    pendingUninstall = app
                    _ui.value = _ui.value.copy(uninstallFor = pkg)
                    return@launch
                }
                val r = c.apps.uninstall(pkg)
                if (r.ok) {
                    L.i("Apps", "uninstalled $pkg")
                    c.apps.invalidateMemory()
                    _ui.value = _ui.value.copy(message = tr("${app.label}: удалено", "${app.label}: uninstalled"))
                    reload()
                } else {
                    L.w("Apps", "uninstall $pkg failed: ${r.detail}")
                    _ui.value = _ui.value.copy(message = tr("${app.label}: не удалось удалить (${r.detail})", "${app.label}: could not uninstall (${r.detail})"))
                }
            } finally {
                done(pkg)
            }
        }
    }

    /** The screen opened (or could not open) the system uninstall dialog asked for in [AppsUi.uninstallFor]. */
    fun uninstallOpened(pkg: String, opened: Boolean) {
        _ui.value = _ui.value.copy(uninstallFor = null)
        val app = pendingUninstall?.takeIf { it.packageName == pkg }
        pendingUninstall = null
        if (opened) {
            // Set only now: a resume before the dialog opened must not read the result early.
            awaitingUninstall = app
            return
        }
        L.w("Apps", "system uninstall dialog for $pkg did not open")
        _ui.value = _ui.value.copy(message = tr("${app?.label ?: pkg}: системный диалог удаления не открылся", "${app?.label ?: pkg}: the system uninstall dialog did not open"))
    }

    /** «Сохранить APK»: a copy in `MCleaner/apk`, for any app (saving changes nothing). */
    fun saveApk(app: AppInfo) {
        val pkg = app.packageName
        if (!start(pkg)) return
        viewModelScope.launch {
            val r = try {
                c.apkStore.save(pkg, app.label)
            } finally {
                done(pkg)
            }
            if (r.ok) {
                L.i("Apps", "saved APK of $pkg: ${r.detail}")
                _ui.value = _ui.value.copy(message = tr("${app.label}: APK сохранён — MCleaner/apk/${r.detail}", "${app.label}: APK saved — MCleaner/apk/${r.detail}"))
            } else {
                L.w("Apps", "save APK of $pkg failed: ${r.detail}")
                _ui.value = _ui.value.copy(message = tr("${app.label}: не удалось сохранить APK (${r.detail})", "${app.label}: could not save the APK (${r.detail})"))
            }
        }
    }

    private val _saved = MutableStateFlow<SavedApksUi?>(null)

    /** «Сохранённые APK» when open; null = closed. */
    val saved: StateFlow<SavedApksUi?> = _saved.asStateFlow()

    fun openSaved() {
        _saved.value = SavedApksUi(working = savedWorking)
        viewModelScope.launch { refreshSaved(note = null) }
    }

    /** Back from the system screen «Выдать доступ» sent the user to: show the folder if access is there now. */
    fun savedResumed() {
        if (_saved.value?.noAccess == true) viewModelScope.launch { refreshSaved(note = null) }
    }

    /** Counts list reads: an older one finishing late must not bring back a file deleted meanwhile. */
    private var savedRead = 0

    fun closeSaved() {
        _saved.value = null
    }

    /** A saved-file action is running; kept here, not in [_saved], so closing and reopening the dialog cannot queue another. */
    private var savedWorking = false

    private suspend fun refreshSaved(note: String?) {
        val read = ++savedRead
        val list = c.apkStore.list()
        val rows = withContext(Dispatchers.IO) {
            list.orEmpty().map { apk ->
                val info = c.apkStore.describe(apk)
                SavedApkRow(apk, info?.first ?: apk.version, info?.second, info?.second?.let(c.apps::installedIsSystem) ?: false)
            }
        }
        val open = _saved.value
        if (read != savedRead) {
            if (open == null && note != null) _ui.value = _ui.value.copy(message = note)
            else if (note != null) _saved.value = open?.copy(note = note)
            return
        }
        if (open != null) _saved.value = open.copy(loading = false, rows = rows, noAccess = list == null, working = savedWorking, note = note ?: open.note)
        else if (note != null) _ui.value = _ui.value.copy(message = note) // closed meanwhile: the result still reaches the user
    }

    /** One saved file action at a time; the list is read again after it. */
    private fun savedAction(block: suspend () -> String) {
        val s = _saved.value ?: return
        if (savedWorking) return
        savedWorking = true
        _saved.value = s.copy(working = true, note = null)
        viewModelScope.launch {
            val note = try {
                block()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                L.w("Apps", "saved APK action failed", e)
                e.message ?: e.javaClass.simpleName
            } finally {
                savedWorking = false
            }
            refreshSaved(note)
        }
    }

    fun deleteSaved(name: String) = savedAction {
        val ok = c.apkStore.delete(name)
        L.i("Apps", "delete saved APK $name: ${if (ok) "deleted" else "failed"}")
        if (ok) tr("Удалён: $name", "Deleted: $name") else tr("Не удалось удалить $name", "Could not delete $name")
    }

    /** [names]: the files the confirmation listed; one saved after it stays. */
    fun deleteAllSaved(names: List<String>) = savedAction {
        val (deleted, failed) = c.apkStore.deleteNames(names)
        L.i("Apps", "delete all saved APKs: $deleted deleted, $failed failed")
        if (failed == 0) tr("Удалено файлов: $deleted", "Files deleted: $deleted")
        else tr("Удалено файлов: $deleted, не удалось: $failed", "Files deleted: $deleted, failed: $failed")
    }

    /** «Установить» is offered for a bundle (checked when unpacked) and for an APK whose package may be reinstalled. */
    fun canReinstall(row: SavedApkRow): Boolean =
        (row.apk.bundle && row.packageName == null) ||
            UninstallPolicy.mayReinstall(row.packageName, selfPackage, row.installedSystem, _ui.value.uninstallProtected)

    fun installSaved(name: String) = savedAction {
        val r = c.apkStore.install(name, c.apps::installedIsSystem, runCatching { c.carProtectedPackages() }.getOrNull())
        if (r.ok) {
            L.i("Apps", "installed $name (${r.detail})")
            reload()
            tr("Установлено: $name", "Installed: $name")
        } else {
            L.w("Apps", "install $name failed: ${r.detail}")
            tr("Не удалось установить $name: ${r.detail}", "Could not install $name: ${r.detail}")
        }
    }

    private companion object {
        const val STALE_MS = 3_000L
        const val DIAG_TIMEOUT_MS = 120_000L
        const val UNINSTALL_RECHECK_MS = 1_500L
    }
}
