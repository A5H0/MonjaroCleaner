package app.mcleaner.ui.maintenance

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.mcleaner.AppContainer
import app.mcleaner.core.i18n.tr
import app.mcleaner.ui.common.FoldState
import app.mcleaner.core.log.L
import app.mcleaner.core.maintenance.CompileStep
import app.mcleaner.core.maintenance.Dexopt
import app.mcleaner.core.maintenance.LaunchGuard
import app.mcleaner.core.maintenance.SpeedSample
import app.mcleaner.core.policy.BackgroundPolicy
import app.mcleaner.core.policy.InstalledApp
import app.mcleaner.domain.CompileReport
import app.mcleaner.domain.LaunchResult
import app.mcleaner.domain.StorageInfo
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** «Замерить запуск»: cold start before and after compiling. */
data class LaunchCompare(val before: LaunchResult?, val after: LaunchResult?)

/** [installed] false: removed since it was listed; kept so «Вернуть» can drop it, never asked about. */
data class NoBackgroundEntry(val packageName: String, val label: String, val restricted: Boolean?, val installed: Boolean = true)

data class MaintenanceUi(
    val loading: Boolean = true,
    /** Apps by dexopt status: how many are prepared well (profile or full) out of all with code. */
    val total: Int = 0,
    val plan: List<CompileStep> = emptyList(),
    /** Current dexopt status of every app with code. */
    val statuses: Map<String, String> = emptyMap(),
    /** Apps of the plan the user keeps ticked. */
    val selected: Set<String> = emptySet(),
    val lastCompile: CompileReport? = null,
    /** Measure the start-up of the compiled apps before and after. */
    val measureLaunch: Boolean = false,
    /** What the launch measurement is doing now; null when it is not running. */
    val measuring: String? = null,
    val launch: Map<String, LaunchCompare> = emptyMap(),
    /** The apps of the run on screen, from the first start-up measurement to the last; empty when none is running. */
    val runSteps: List<CompileStep> = emptyList(),
    /** «Остановить» was pressed: the app in work is finished first. */
    val stopping: Boolean = false,
    /** Apps Android refused to compile: left out of the plan until they update. */
    val refused: List<String> = emptyList(),
    val refusedSystem: List<String> = emptyList(),
    /** Already compiled as well as MCleaner would do it, so not in the plan; fully compiled first. */
    val ready: List<String> = emptyList(),
    /** Rolled back by the user: not compiled until returned to the list. */
    val rolledBack: List<String> = emptyList(),
    /** The [ready] apps with «Откатить» → the mode it returns. */
    val rollBackTo: Map<String, String> = emptyMap(),
    /** Compiled by the firmware only. */
    val prebuilt: Set<String> = emptySet(),
    /** System apps the firmware did not compile well: offered apart, never ticked by MCleaner, never compiled weekly. */
    val system: List<CompileStep> = emptyList(),
    val systemSelected: Set<String> = emptySet(),
    val systemTotal: Int = 0,
    /** What «Авто» gives each listed app, and the modes the user picked instead. */
    val autoModes: Map<String, String> = emptyMap(),
    val chosenModes: Map<String, String> = emptyMap(),
    /** The app being rolled back now. */
    val rollingBack: String? = null,
    val labels: Map<String, String> = emptyMap(),
    val storage: StorageInfo? = null,
    val speed: List<SpeedSample> = emptyList(),
    val testing: Boolean = false,
    /** «Обслужить сейчас», compile or trim is running (compile progress alone ends before the trim starts). */
    val working: Boolean = false,
    val noBackground: List<NoBackgroundEntry> = emptyList(),
    /** From the boost history: often stopped apps that can be restricted (package, times). */
    val suggestions: List<Pair<String, Int>> = emptyList(),
    val candidates: List<InstalledApp> = emptyList(),
    val message: String? = null,
)

/**
 * The submenus of «Обслуживание»; «Обслуживание» itself is short and always open. [MINE], [SYSTEM], [READY] and
 * [ROLLED_BACK] are inside [COMPILE]. The names are saved.
 */
enum class MaintenanceBlock { COMPILE, STORAGE, BACKGROUND, MINE, SYSTEM, READY, ROLLED_BACK }

class MaintenanceViewModel(private val c: AppContainer) : ViewModel() {
    private val _ui = MutableStateFlow(MaintenanceUi())
    val ui: StateFlow<MaintenanceUi> = _ui.asStateFlow()
    val compile = c.maintenance.compiler.progress
    val trim = c.maintenance.trim
    val trimUnsupported = c.maintenance.trimUnsupported
    val access = c.access.state
    val settings = c.settings.settings

    val folds = FoldState.of(c.appContext, "maintenance_screen", MaintenanceBlock.entries) { it == MaintenanceBlock.COMPILE || it == MaintenanceBlock.MINE }

    private var job: Job? = null
    private var refreshJob: Job? = null

    init {
        refresh()
        viewModelScope.launch {
            c.maintenance.compiler.progress.map { it != null }.distinctUntilChanged().drop(1).collect { started ->
                // The weekly run: an older result is out of date, and so is the list once it ends.
                if (started && _ui.value.runSteps.isEmpty() && compile.value?.steps?.isNotEmpty() == true) _ui.value = _ui.value.copy(lastCompile = null, launch = emptyMap())
                if (!started) refresh()
            }
        }
    }

    private var refreshAgain = false

    /** The app whose mode was just picked: ticked once it is on its list. */
    private var justPicked: String? = null

    /** One refresh at a time; a request during one (after «Ограничить», «Вернуть») runs once more after it. */
    fun refresh() {
        if (refreshJob?.isActive == true) {
            refreshAgain = true
            return
        }
        refreshAgain = false
        refreshJob = viewModelScope.launch {
            _ui.value = _ui.value.copy(loading = true)
            val installed = c.apps.installedApps()
            val labels = installed.associate { it.packageName to it.label }
            val dexopt = c.maintenance.dexopt()
            val statuses = dexopt.statuses
            val overview = c.compileOverview(dexopt, installed)
            val plan = overview.plan
            val ready = overview.ready.sortedWith(compareByDescending<String> { Dexopt.rank(statuses[it].orEmpty()) }.thenBy { labels[it]?.lowercase() ?: it })
            val refused = overview.refused.sortedBy { labels[it]?.lowercase() ?: it }
            val s = c.settings.current()
            val protected = c.apps.carUsabilityPackages() + c.apps.freezeProtectedPackages()
            val canRestrict = { pkg: String ->
                installed.firstOrNull { it.packageName == pkg }?.let { a ->
                    BackgroundPolicy.canRestrict(app.mcleaner.core.model.AppInfo(a.packageName, a.label, a.isSystem, false, null, null, false), c.appContext.packageName, s.whitelist, protected)
                } ?: false
            }
            val top = app.mcleaner.core.history.BoostHistory.topStopped(c.history.load(), limit = 20)
            // A removed app stays in the list: appops only fails on it (255 «No UID» on every refresh), so it is not asked.
            val installedNames = installed.mapTo(HashSet()) { it.packageName }
            val entries = s.noBackground.sorted().map {
                if (it in installedNames) NoBackgroundEntry(it, labels[it] ?: it, c.backgroundLimiter.state(it))
                else NoBackgroundEntry(it, labels[it] ?: it, restricted = null, installed = false)
            }
            // Every suspending read first: the state is copied only after them, so a speed test or a tick that
            // finished meanwhile is not overwritten with the old value.
            val storage = c.maintenance.storageInfo()
            val speed = c.maintenance.speedHistory()
            val prev = _ui.value
            // Keep the user's ticks across refreshes; new plan entries start ticked.
            val known = prev.plan.map { it.packageName }.toSet()
            // A pick made during this refresh is not in it yet: kept for the next one.
            val picked = justPicked.also { if (!refreshAgain) justPicked = null }
            val selected = plan.map { it.packageName }.filter { it !in known || it in prev.selected || it == picked }.toSet()
            _ui.value = prev.copy(
                // Another one follows: the lists are out of date already.
                loading = refreshAgain,
                total = overview.total,
                systemTotal = overview.systemTotal,
                plan = plan,
                refused = refused,
                refusedSystem = overview.refusedSystem.sortedBy { labels[it]?.lowercase() ?: it },
                ready = ready,
                rolledBack = overview.rolledBack.sortedBy { labels[it]?.lowercase() ?: it },
                rollBackTo = overview.rollBackTo,
                prebuilt = dexopt.prebuilt,
                system = overview.system.sortedBy { labels[it.packageName]?.lowercase() ?: it.packageName },
                systemSelected = (prev.systemSelected + setOfNotNull(picked)) intersect overview.system.map { it.packageName }.toSet(),
                autoModes = overview.auto,
                chosenModes = overview.chosen,
                statuses = statuses,
                selected = selected,
                labels = labels,
                storage = storage,
                speed = speed,
                noBackground = entries,
                suggestions = BackgroundPolicy.suggestions(top, s.noBackground, canRestrict).take(5),
                candidates = installed.filter { canRestrict(it.packageName) && it.packageName !in s.noBackground }.sortedBy { it.label.lowercase() },
            )
        }.also { job -> job.invokeOnCompletion { if (refreshAgain) viewModelScope.launch { refresh() } } }
    }

    fun toggle(pkg: String) {
        val u = _ui.value
        _ui.value = u.copy(selected = if (pkg in u.selected) u.selected - pkg else u.selected + pkg)
    }

    fun selectAll(on: Boolean) {
        val u = _ui.value
        _ui.value = u.copy(selected = if (on) u.plan.map { it.packageName }.toSet() else emptySet())
    }

    fun toggleSystem(pkg: String) {
        val u = _ui.value
        _ui.value = u.copy(systemSelected = if (pkg in u.systemSelected) u.systemSelected - pkg else u.systemSelected + pkg)
    }

    /** The user's choice of how to compile [pkg]; null: MCleaner decides. The weekly run follows it too. */
    fun setMode(pkg: String, mode: String?) {
        c.maintenance.compiler.setMode(pkg, mode)
        justPicked = pkg
        // At once: until the lists show the choice, nothing may be compiled by the old one.
        _ui.value = _ui.value.copy(loading = true)
        refresh()
    }

    /** «Скомпилировать системные». */
    fun compileSystem() = runJob {
        val u = _ui.value
        compileMessage(compileSteps(u.system.filter { it.packageName in u.systemSelected }, u.measureLaunch))
    }

    private fun chosen() = _ui.value.let { u -> u.plan.filter { it.packageName in u.selected } }

    /** «Обслужить сейчас»: compile the ticked apps, then trim the storage. */
    fun runAll() = runJob {
        val report = compileChosen()
        // The trim may take minutes: the list must not offer the compiled apps meanwhile.
        refresh()
        c.maintenance.trimStorage()
        c.settings.setLastMaintenance(System.currentTimeMillis())
        compileMessage(report)
    }

    fun compileOnly() = runJob {
        compileMessage(compileChosen())
    }

    fun setMeasureLaunch(on: Boolean) {
        _ui.value = _ui.value.copy(measureLaunch = on)
    }

    /** «Попробовать снова»: the app goes back to the plan. */
    fun retryRefused(pkg: String) {
        c.maintenance.compiler.forgetRefusal(pkg)
        refresh()
    }

    /** «Откатить»: the state before the compile, and out of the plan. */
    fun rollBack(pkg: String) = _ui.value.rollBackTo[pkg]?.let { rollBack(pkg, it) }

    private fun rollBack(pkg: String, mode: String) = runJob {
        _ui.value = _ui.value.copy(rollingBack = pkg)
        try {
            val name = _ui.value.labels[pkg] ?: pkg
            if (c.maintenance.compiler.rollBack(pkg, mode)) {
                // «Полностью: должно открываться быстрее» is no longer true for it.
                val left = _ui.value.lastCompile?.let { r -> r.copy(outcomes = r.outcomes.filter { it.packageName != pkg }) }
                _ui.value = _ui.value.copy(lastCompile = left?.takeIf { it.outcomes.isNotEmpty() })
                tr("«$name» снова в состоянии «${CompileText.status(mode)}»", "«$name» is back to «${CompileText.status(mode)}»")
            } else tr("Не удалось откатить «$name»", "Could not roll back «$name»")
        } finally {
            _ui.value = _ui.value.copy(rollingBack = null)
        }
    }

    /** «Вернуть в список»: may be compiled again. */
    fun forgetRollback(pkg: String) {
        c.maintenance.compiler.forgetRollback(pkg)
        refresh()
    }

    /** Compiles the ticked apps; with «Замерить запуск», measures them before and after. */
    private suspend fun compileChosen(): CompileReport = compileSteps(chosen(), _ui.value.measureLaunch)

    private suspend fun compileSteps(steps: List<CompileStep>, measure: Boolean): CompileReport {
        if (steps.isNotEmpty()) folds.set(MaintenanceBlock.COMPILE, false)
        val (targets, skipped) = if (measure) measurable(steps.map { it.packageName }) else emptyMap<String, String>() to emptyMap()
        _ui.value = _ui.value.copy(launch = emptyMap(), lastCompile = null, runSteps = steps)
        try {
            val before = skipped + measureAll(targets, tr("до компиляции", "before compiling"))
            val report = c.maintenance.compile(steps)
            // Shown at once: a stop during the measurement after it must not lose a finished compile.
            _ui.value = _ui.value.copy(lastCompile = report, launch = before.mapValues { LaunchCompare(it.value, null) })
            val compiled = report.outcomes.filter { it.ok }.map { it.packageName }.toSet()
            val again = targets.filterKeys { it in compiled && before[it] is LaunchResult.Measured }
            val after = measureAll(again, tr("после компиляции", "after compiling"))
            _ui.value = _ui.value.copy(launch = before.mapValues { LaunchCompare(it.value, after[it.key]) })
            return report
        } finally {
            _ui.value = _ui.value.copy(measuring = null, runSteps = emptyList())
        }
    }

    /** Which of [pkgs] can be measured (→ the screen to open), and why the others cannot. */
    private suspend fun measurable(pkgs: List<String>): Pair<Map<String, String>, Map<String, LaunchResult>> {
        val protected = c.apps.carUsabilityPackages() + c.apps.freezeProtectedPackages()
        val targets = LinkedHashMap<String, String>()
        val skipped = LinkedHashMap<String, LaunchResult>()
        for (p in pkgs) {
            val screen = c.launchScreen(p)
            val skip = LaunchGuard.check(p, c.appContext.packageName, protected, screen)
            if (skip != null) skipped[p] = LaunchResult.Skipped(CompileText.skip(skip))
            else if (screen != null) targets[p] = screen.component
        }
        return targets to skipped
    }

    private suspend fun measureAll(targets: Map<String, String>, stage: String): Map<String, LaunchResult> {
        val out = LinkedHashMap<String, LaunchResult>()
        for ((i, e) in targets.entries.withIndex()) {
            val name = _ui.value.labels[e.key] ?: e.key
            _ui.value = _ui.value.copy(measuring = tr("Замеряю запуск «$name» $stage (${i + 1} из ${targets.size})", "Measuring start-up of «$name» $stage (${i + 1} of ${targets.size})"))
            out[e.key] = c.launchMeter.measure(e.key, e.value)
        }
        // Otherwise «…до компиляции» would stay on screen while the compile runs.
        _ui.value = _ui.value.copy(measuring = null)
        return out
    }

    private fun compileMessage(r: CompileReport): String {
        val ok = r.outcomes.count { it.ok }
        return tr("Скомпилировано $ok из ${r.outcomes.size}", "Compiled $ok of ${r.outcomes.size}")
    }

    fun trim() = runJob {
        val p = c.maintenance.trimStorage()
        if (p.events.isEmpty() && !p.timedOut) tr("Не удалось запустить обслуживание накопителя", "Could not start the storage trim") else null
    }

    fun stop() {
        val j = job?.takeIf { it.isActive } ?: return
        _ui.value = _ui.value.copy(stopping = true)
        j.cancel()
        L.i("Maintenance", "stopped by user")
    }

    fun speedTest() {
        if (_ui.value.testing) return
        viewModelScope.launch {
            val free = android.os.StatFs(c.appContext.filesDir.path).availableBytes
            if (free < 1024L * 1024 * 1024) {
                _ui.value = _ui.value.copy(message = tr("Для теста нужно хотя бы 1 ГБ свободного места", "The test needs at least 1 GB of free space"))
                return@launch
            }
            _ui.value = _ui.value.copy(testing = true)
            try {
                // Read test: APKs of apps that are not running, so their files are unlikely to be in memory.
                val notRunning = c.apps.loadApps(light = true).filter { !it.isRunning }.map { it.packageName }
                val pm = c.appContext.packageManager
                val files = notRunning.mapNotNull { runCatching { File(pm.getApplicationInfo(it, 0).sourceDir) }.getOrNull() }
                val r = c.maintenance.speedTest(files)
                val speed = c.maintenance.speedHistory()
                _ui.value = _ui.value.copy(speed = speed, message = if (r == null) tr("Тест не удался", "Test failed") else null)
            } finally {
                _ui.value = _ui.value.copy(testing = false)
            }
        }
    }

    fun setNoBackground(pkg: String, on: Boolean) {
        viewModelScope.launch {
            c.settings.setNoBackground(pkg, on)
            val ok = c.backgroundLimiter.set(pkg, on)
            val name = _ui.value.labels[pkg] ?: pkg
            if (!ok) _ui.value = _ui.value.copy(message = tr("Система не приняла настройку для «$name»", "The system did not accept the setting for «$name»"))
            refresh()
        }
    }

    fun setWeekly(on: Boolean) {
        viewModelScope.launch {
            c.settings.setWeeklyMaintenance(on)
            c.syncBackgroundWork()
        }
    }

    private val icons = java.util.concurrent.ConcurrentHashMap<String, ImageBitmap>()

    suspend fun icon(pkg: String): ImageBitmap? = icons[pkg] ?: withContext(Dispatchers.IO) {
        runCatching { c.appContext.packageManager.getApplicationIcon(pkg).toBitmap(96, 96).asImageBitmap() }
            .getOrNull()?.also { icons[pkg] = it }
    }

    fun consumeMessage() {
        _ui.value = _ui.value.copy(message = null)
    }

    private fun runJob(block: suspend () -> String?) {
        if (job?.isCompleted == false) return
        _ui.value = _ui.value.copy(working = true)
        job = viewModelScope.launch {
            val msg = try {
                block()
            } catch (e: kotlinx.coroutines.CancellationException) {
                _ui.value = _ui.value.copy(message = tr("Остановлено", "Stopped"))
                // What did finish (a compile before the stop) shows in the plan and the states.
                refresh()
                throw e
            } finally {
                _ui.value = _ui.value.copy(working = false, stopping = false)
            }
            if (msg != null) _ui.value = _ui.value.copy(message = msg)
            refresh()
        }
    }
}
