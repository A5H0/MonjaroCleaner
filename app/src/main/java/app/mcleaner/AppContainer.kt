package app.mcleaner

import android.app.ActivityManager
import android.content.Context
import app.mcleaner.core.junk.JunkScanner
import app.mcleaner.core.policy.BoostContext
import app.mcleaner.auto.AutoBoostScheduler
import app.mcleaner.auto.WakeWatchService
import app.mcleaner.core.history.BoostRecord
import app.mcleaner.core.history.BoostSource
import app.mcleaner.core.policy.LowMemoryGate
import app.mcleaner.data.AppsRepository
import app.mcleaner.data.HistoryStore
import app.mcleaner.domain.BoostReport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import app.mcleaner.privileged.ShizukuState
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import app.mcleaner.core.access.RootLoss
import app.mcleaner.core.access.RootState
import app.mcleaner.core.log.L
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import app.mcleaner.data.MCleanerFolder
import app.mcleaner.data.SettingsStore
import app.mcleaner.data.SystemStatsRepository
import app.mcleaner.domain.BoostUseCase
import app.mcleaner.domain.CacheCleaner
import app.mcleaner.domain.FreezeManager
import app.mcleaner.domain.JunkCleaner
import app.mcleaner.privileged.ShizukuPrivileged
import app.mcleaner.update.UpdateManager

/** Manual DI. [access] is handed out as `Privileged`: own root or Shizuku, unavailable when neither is ready. */
class AppContainer(context: Context) {
    val appContext: Context = context.applicationContext

    /** First: sets the app language before any text is produced. */
    val ui = app.mcleaner.data.UiPrefs(appContext)
    val settings = SettingsStore(appContext)
    val startup = app.mcleaner.data.StartupStore(appContext)
    /** Its own scope: connecting must survive the screen that asked for it. */
    val root = app.mcleaner.privileged.RootPrivileged(
        appContext.applicationInfo.sourceDir, CoroutineScope(SupervisorJob() + Dispatchers.Default),
        failedBefore = listOf(RootState.DENIED, RootState.FAILED).firstOrNull { it.name == startup.rootFailure },
        onGaveUp = {
            // Not a root to rely on: it has to last through a restart anew before Shizuku may go.
            startup.rootBoots.forget()
            appScope.launch { rootLost() }
        },
    ) {
        startup.rootBoots.mark()
        startup.rootFailure = null
        startup.clearRootLoss()
    }
    val shizuku = ShizukuPrivileged(appContext, bindEarly = { startup.rootBoots.count == 0 })
    val access = app.mcleaner.privileged.FullAccess(root, shizuku, CoroutineScope(SupervisorJob() + Dispatchers.Default))
    val shizukuRemover: app.mcleaner.domain.ShizukuRemover by lazy { app.mcleaner.domain.ShizukuRemover.of(appContext, root) { startup.rootBoots.count } }
    val shizukuFarewell: app.mcleaner.domain.ShizukuFarewell by lazy {
        app.mcleaner.domain.ShizukuFarewell(
            shizukuRemover,
            agreed = { settings.current().removeShizuku },
            onRemoved = {
                settings.setShizukuAutostart(false)
                shizuku.refresh()
            },
            forget = { settings.setRemoveShizuku(null) },
            tell = { app.mcleaner.auto.AccessNotices.shizukuRemoved(appContext) },
        )
    }
    val stats = SystemStatsRepository(appContext, access)
    val apps = AppsRepository(appContext, access)
    val cacheCleaner = CacheCleaner(access) { android.os.Environment.getExternalStorageDirectory().path }
    /** The order of icons in the car launcher's all-apps window («Приложения» → «Иконки лаунчера»). */
    val launcherLayout by lazy { app.mcleaner.domain.LauncherLayout(access) }
    val launcherApps by lazy { app.mcleaner.data.LauncherApps(appContext) }
    val launcherWatch by lazy {
        app.mcleaner.domain.LauncherWatch(
            launcherLayout, appContext.getSharedPreferences("launcher", Context.MODE_PRIVATE), appScope,
            onRolledBack = { s ->
                appScope.launch {
                    android.widget.Toast.makeText(
                        appContext,
                        app.mcleaner.ui.icons.IconTexts.rolledBack(s),
                        android.widget.Toast.LENGTH_LONG,
                    ).show()
                }
            },
        )
    }
    val junkCleaner = JunkCleaner(
        access, JunkScanner(), selfPackage = appContext.packageName, installedPackages = { apps.knownPackages() },
        // Background priority also puts the thread's disk reads behind everyone else's. Idle threads end.
        autoDispatcher = java.util.concurrent.ThreadPoolExecutor(
            0, 1, 5, java.util.concurrent.TimeUnit.SECONDS, java.util.concurrent.LinkedBlockingQueue(),
        ) { r ->
            Thread({
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
                r.run()
            }, "auto-clean")
        }.asCoroutineDispatcher(),
    )

    /** One junk scan or delete at a time, by hand or automatic. */
    val junkLock = Mutex()
    val autoCleaner by lazy {
        app.mcleaner.domain.AutoCleaner(
            cleaner = junkCleaner,
            lock = junkLock,
            plan = {
                val s = settings.current()
                app.mcleaner.domain.AutoCleaner.Plan(s.autoClean, s.autoCleanSystemLogs, s.whitelist, s.lastAutoCleanMs, s.excludedFolders)
            },
            inUse = ::appsInUse,
            ready = {
                access.refresh()
                apps.hasAllFilesAccess() && withTimeoutOrNull(30_000) { access.state.first { it.ready } } != null
            },
            save = { settings.setLastAutoClean(it) },
            now = System::currentTimeMillis,
            uptimeMs = android.os.SystemClock::elapsedRealtime,
        )
    }
    val folder = MCleanerFolder(appContext, apps::hasAllFilesAccess)
    val updates = UpdateManager(appContext, access, folder)
    val apkStore = app.mcleaner.data.ApkStore(appContext, access, folder)
    val history = HistoryStore(appContext)
    val cpuHistory = app.mcleaner.data.CpuHistoryStore(java.io.File(appContext.filesDir, "cpu_history.jsonl"))
    val shizukuInstaller = app.mcleaner.privileged.ShizukuInstaller(appContext)
    val adbAutostart = app.mcleaner.privileged.AdbAutostart(appContext)

    val maintenance = app.mcleaner.domain.Maintenance(appContext, access)
    val launchMeter by lazy { app.mcleaner.domain.LaunchMeter(access, ::bringToFront) }

    /** MCleaner's task to the front as it was: `am start` could open a second copy of the screen instead. */
    private suspend fun bringToFront() = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
        runCatching {
            // The task of the main screen with its screens alive: not the boost shortcut's own task, and not a task
            // whose screens are gone (moving that one would start it anew).
            appContext.getSystemService(android.app.ActivityManager::class.java).appTasks.firstOrNull { t ->
                // A task gone meanwhile throws here: skip it, keep looking.
                val info = runCatching { t.taskInfo }.getOrNull() ?: return@firstOrNull false
                info.numActivities > 0 && info.baseIntent?.component?.className == MainActivity::class.java.name
            }?.moveToFront()
        }
            .onFailure { L.w("Maintenance", "could not bring MCleaner back", it) }
        Unit
    }

    /** The app's launcher screen and the processes the app runs in; null for apps without a screen, or if unreadable. */
    suspend fun launchScreen(pkg: String): app.mcleaner.core.maintenance.LaunchScreen? = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        runCatching {
            val pm = appContext.packageManager
            val component = pm.getLaunchIntentForPackage(pkg)?.component ?: return@runCatching null
            // One kind at a time: all of them at once may not fit into one answer of the package manager.
            val processes = listOf(android.content.pm.PackageManager.GET_ACTIVITIES, android.content.pm.PackageManager.GET_SERVICES, android.content.pm.PackageManager.GET_RECEIVERS, android.content.pm.PackageManager.GET_PROVIDERS)
                .flatMap { kind ->
                    val i = pm.getPackageInfo(pkg, kind)
                    listOfNotNull(i.activities, i.services, i.receivers, i.providers).flatMap { parts -> parts.map { it.processName } }
                }
            app.mcleaner.core.maintenance.LaunchScreen(component.flattenToShortString(), processes.toSet() + pm.getActivityInfo(component, 0).processName)
        }.getOrNull()
    }
    val autostart = app.mcleaner.data.AutostartRepository(appContext, access, apps, startup)
    val backgroundLimiter = app.mcleaner.domain.BackgroundLimiter(access)

    /** Whitelist and the launcher fully (navigator, music, home screen), other user apps by profile, unless the user picked the mode. */
    suspend fun compileOverview(
        dexopt: app.mcleaner.domain.Maintenance.DexoptState,
        installed: List<app.mcleaner.core.policy.InstalledApp>,
    ): app.mcleaner.core.maintenance.CompileOverview {
        val important = settings.current().whitelist + setOfNotNull(apps.launcherPackage())
        val userApps = installed.filter { !it.isSystem }.map { it.packageName }.toSet() - appContext.packageName
        val names = installed.map { it.packageName }.toSet()
        return app.mcleaner.core.maintenance.CompileOverview.of(
            dexopt.statuses, userApps, important,
            // Android refuses these again on every run until the app updates.
            refused = maintenance.compiler.refused() intersect names,
            rolledBack = maintenance.compiler.rolledBack() intersect names,
            systemApps = installed.filter { it.isSystem }.map { it.packageName }.toSet() intersect apps.openablePackages(),
            prebuilt = dexopt.prebuilt,
            before = maintenance.compiler.rollbackTargets(),
            modes = maintenance.compiler.modes(),
        )
    }

    /** «Чистить мусор автоматически», from «Очистка» or «Настройки». */
    suspend fun setAutoClean(frequency: app.mcleaner.core.junk.AutoCleanFrequency) {
        settings.setAutoClean(frequency)
        syncBackgroundWork()
        if (frequency != app.mcleaner.core.junk.AutoCleanFrequency.OFF) app.mcleaner.auto.AutoCleanWorker.checkAfterChange(appContext)
    }

    /** A fresh meter: each user (the live CPU tab, the background history) keeps its own previous reading. */
    fun newCpuMeter() = app.mcleaner.domain.CpuMeter(access, apps::installedPackageNames, android.os.SystemClock::elapsedRealtime)
    val traffic by lazy { app.mcleaner.domain.TrafficReader(access) { uid -> appContext.packageManager.getPackagesForUid(uid)?.toList().orEmpty() } }
    val crashes by lazy { app.mcleaner.domain.CrashReader(access) }
    val systemLogger by lazy { app.mcleaner.domain.SystemLoggerCheck(access, keepOffWanted = { settings.current().systemLogOff }) }
    val diagnostics by lazy { app.mcleaner.domain.AppDiagnostics(appContext, access) }
    val logExporter by lazy { app.mcleaner.domain.LogExporter(this, (appContext as MCleanerApp).logSink) }

    /** Journal: state changes of Shizuku, updates and settings, as they happen. */
    fun startJournalWatchers() {
        appScope.launch {
            shizuku.state.collect {
                L.i("Shizuku", "state $it")
                if (it == ShizukuState.NOT_INSTALLED) shizukuFarewell.forgetIfGone()
            }
        }
        appScope.launch {
            root.state.collectLatest {
                if (it != RootState.READY) return@collectLatest
                // Not at once: a root that works only for a moment after a boot must not cost the user Shizuku.
                delay(REMOVE_SHIZUKU_DELAY_MS)
                appScope.launch { shizukuFarewell.ifAgreed() } // no longer cut off by a change of the state
            }
        }
        appScope.launch { root.state.collect { L.i("Root", "state $it") } }
        appScope.launch {
            // By the settings, not by RootState.OFF: every start of MCleaner begins with that one.
            combine(access.state, settings.settings) { a, s -> a.ready || !s.rootEnabled }.distinctUntilChanged().collect {
                if (it) app.mcleaner.auto.AccessNotices.cancelRootLost(appContext)
            }
        }
        appScope.launch { settings.settings.map { it.rootEnabled }.distinctUntilChanged().collect(root::setEnabled) }
        // «Запись логов выключена»: also when the full mode comes up later than the boot worker waited (started by hand).
        appScope.launch {
            access.state.map { it.ready }.distinctUntilChanged().collect {
                if (it && settings.current().systemLogOff) {
                    runCatching { systemLogger.keepOff() }.onFailure { e -> L.w("SysLog", "keep off once ready failed", e) }
                }
            }
        }
        appScope.launch {
            // Short entries: the stage and the version, download progress only every 25 %, never the release notes.
            var last: String? = null
            updates.state.collect { st ->
                val line = when (st) {
                    is app.mcleaner.update.UpdateState.Downloading -> "downloading ${st.release.version}: ${(st.progress * 100).toInt() / 25 * 25}%"
                    is app.mcleaner.update.UpdateState.Available -> "available ${st.release.version}"
                    is app.mcleaner.update.UpdateState.NeedsPermission -> "needs install permission for ${st.release.version}"
                    is app.mcleaner.update.UpdateState.Installing -> "installing ${st.release.version}"
                    is app.mcleaner.update.UpdateState.Failed -> "failed ${st.release.version}: ${st.message}"
                    is app.mcleaner.update.UpdateState.CheckFailed -> "check failed: ${st.message}"
                    // Not javaClass.simpleName: R8 renames classes in the release build («vc2»).
                    app.mcleaner.update.UpdateState.Idle -> "idle"
                    app.mcleaner.update.UpdateState.Checking -> "checking"
                    app.mcleaner.update.UpdateState.UpToDate -> "up to date"
                }
                if (line != last) L.i("Update", line)
                last = line
            }
        }
        appScope.launch {
            var before: app.mcleaner.data.Settings? = null
            settings.settings.collect { s ->
                val b = before
                if (b == null) L.i("Settings", "loaded $s") else if (b != s) L.i("Settings", "changed ${settingsDiff(b, s)}")
                before = s
            }
        }
    }

    /** Root is turned on but does not come back: Shizuku instead, by itself or with the user's help. */
    private suspend fun rootLost() {
        shizuku.refresh()
        // Shizuku may still be on its way up.
        withTimeoutOrNull(2_000) { access.state.first { it.ready } }
        val next = RootLoss.next(access.state.value, settings.current().shizukuAutostart)
        L.w("Root", "does not come back, ${access.state.value}: $next")
        if (next == RootLoss.Next.NOTHING || !startup.firstRootLoss()) return
        if (next == RootLoss.Next.START) app.mcleaner.auto.ShizukuAutostartWorker.enqueue(appContext)
        else app.mcleaner.auto.AccessNotices.rootLost(appContext, next)
    }

    private fun settingsDiff(a: app.mcleaner.data.Settings, b: app.mcleaner.data.Settings): String {
        fun <T> field(name: String, f: (app.mcleaner.data.Settings) -> T): String? {
            val x = f(a)
            val y = f(b)
            return when {
                x == y -> null
                x is Set<*> && y is Set<*> -> "$name +${y - x} -${x - y}"
                else -> "$name $x -> $y"
            }
        }
        return listOfNotNull(
            field("whitelist") { it.whitelist }, field("frozen") { it.frozen }, field("noBackground") { it.noBackground },
            field("autoBoost") { it.autoBoost }, field("stopGoogle") { it.stopGoogle }, field("scheduleMinutes") { it.scheduleMinutes },
            field("lowMemoryAlert") { it.lowMemoryAlert }, field("lowMemoryPercent") { it.lowMemoryPercent },
            field("rootEnabled") { it.rootEnabled }, field("removeShizuku") { it.removeShizuku }, field("shizukuAutostart") { it.shizukuAutostart }, field("keepRunning") { it.keepRunning }, field("gentleTrim") { it.gentleTrim },
            field("weeklyMaintenance") { it.weeklyMaintenance }, field("noAutostart") { it.noAutostart }, field("lastMaintenanceMs") { it.lastMaintenanceMs },
            field("lastAutoBoostMs") { it.lastAutoBoostMs }, field("systemLogOff") { it.systemLogOff },
            field("autoClean") { it.autoClean }, field("autoCleanSystemLogs") { it.autoCleanSystemLogs },
            field("lastAutoClean") { it.lastAutoClean },
            field("excludedFolders") { it.excludedFolders },
        ).joinToString("; ")
    }

    /** Outlives activities: boosts started from the home-screen icon, widget or notification. */
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private val boostLock = Mutex()

    /** Every boost goes through here so that it lands in the history. One at a time. */
    suspend fun runBoost(source: BoostSource): BoostReport = boostLock.withLock {
        // The widget may have just started MCleaner: own root needs a moment, and without it nothing would be stopped.
        if (!access.isAvailable && settings.current().rootEnabled) {
            root.setEnabled(true)
            root.awaitReady(ROOT_BOOST_WAIT_MS)
        }
        L.i("Boost", "start, source $source, ${access.state.value}")
        val t0 = android.os.SystemClock.elapsedRealtime()
        val report = try {
            boost.run(clearCache = source != BoostSource.SCHEDULE)
        } catch (e: Exception) {
            L.e("Boost", "failed", e)
            throw e
        } finally {
            apps.invalidateMemory()
        }
        L.i(
            "Boost",
            "done in ${android.os.SystemClock.elapsedRealtime() - t0} ms: stopped ${report.stoppedPackages}, failed ${report.failed}, " +
                "freed RAM ${report.freedRamKb} KB, cache ${report.freedCacheBytes} B, full ${report.fullMode}, protection unknown ${report.protectionUnavailable}",
        )
        history.add(
            BoostRecord(
                timeMs = System.currentTimeMillis(),
                source = source,
                freedRamKb = report.freedRamKb,
                freedCacheBytes = report.freedCacheBytes,
                stopped = report.stoppedPackages,
            ),
        )
        report
    }

    /**
     * A start-of-drive signal: boot, phone over Bluetooth, time set, or the home-screen widget (Android updates
     * widgets at boot even for force-stopped apps, so the widget starts MCleaner where the firmware stops it).
     * The first signal of a boot does the full start; later ones only keep the background service running.
     */
    private val startLock = kotlinx.coroutines.sync.Mutex()

    suspend fun onStartSignal(trigger: String, afterRealBoot: Boolean) {
        // Boot and the widget update arrive together: only one of them may do the full start.
        val (boot, what) = startLock.withLock {
            val boot = startup.bootCount()
            val what = app.mcleaner.core.policy.StartupGate.action(boot, startup.lastStartedBoot)
            L.i("Boot", "$trigger: boot $boot, last started in ${startup.lastStartedBoot} -> $what")
            if (what == app.mcleaner.core.policy.StartupGate.Action.FULL_START) startup.markStarted(boot, trigger)
            boot to what
        }
        syncBackgroundWork()
        if (what != app.mcleaner.core.policy.StartupGate.Action.FULL_START) return
        val s = settings.current()
        // REPLACE: work left pending from the previous drive (the unit was turned off early) starts afresh.
        if (s.autoBoost) AutoBoostScheduler.schedule(appContext, app.mcleaner.core.policy.AutoBoostGate.BOOT_DELAY_MS, replace = true)
        // After a real boot adbd may still be starting: first attempt a bit later, then retries.
        if (s.shizukuAutostart) app.mcleaner.auto.ShizukuAutostartWorker.enqueue(appContext, delayMs = if (afterRealBoot) 20_000 else 5_000, replace = true)
        // Apps the user does not want at start: stop them again once they have had time to come up.
        if (s.noAutostart.isNotEmpty()) app.mcleaner.auto.AutostartEnforceWorker.enqueue(appContext)
        // The firmware starts its log writer with every boot: stop it again if the user turned it off.
        if (s.systemLogOff) app.mcleaner.auto.SystemLogOffWorker.enqueue(appContext)
        if (s.autoClean != app.mcleaner.core.junk.AutoCleanFrequency.OFF) app.mcleaner.auto.AutoCleanWorker.checkAfterStart(appContext)
        // Remember how apps started in this boot before the head unit's log overwrites it.
        app.mcleaner.auto.AutostartSnapshotWorker.enqueue(appContext, replace = true)
        L.i("Boot", "full start for boot $boot")
    }

    /** Start/stop the background service and the periodic boost to match the settings. */
    suspend fun syncBackgroundWork() {
        val s = settings.current()
        if (LowMemoryGate.serviceNeeded(s.autoBoost, s.lowMemoryAlert, s.keepRunning)) WakeWatchService.start(appContext) else WakeWatchService.stop(appContext)
        AutoBoostScheduler.schedulePeriodic(appContext, s.scheduleMinutes)
        app.mcleaner.auto.MaintenanceWorker.schedule(appContext, s.weeklyMaintenance)
        app.mcleaner.auto.AutoCleanWorker.schedule(appContext, s.autoClean != app.mcleaner.core.junk.AutoCleanFrequency.OFF)
    }

    /**
     * Restores settings from `/sdcard/MCleaner/settings.json` on the first run of an install.
     * Waits (does nothing) while there is no file access, so a reinstall without access cannot wipe the backup.
     * Safe to call repeatedly and concurrently: at start, on every settings change and whenever access may have
     * appeared (Shizuku granted). File I/O runs on Dispatchers.IO; writes are serialized inside [folder].
     */
    suspend fun syncSettingsBackup() {
        kotlinx.coroutines.withContext(Dispatchers.IO) {
            if (!settings.isInitialized()) {
                val read = folder.readBackup() ?: return@withContext
                val backup = read.getOrNull()
                // Language and theme only when this call really restored the backup (not a second, late caller).
                if (settings.initialize(backup) && backup != null) {
                    kotlinx.coroutines.withContext(Dispatchers.Main) { ui.applyBackup(backup.language, backup.theme) }
                }
            }
            folder.writeBackup { backupSnapshot(settings.current()) }
        }
    }

    /** What goes into settings.json: the settings plus language and theme (kept apart, in [ui]). */
    fun backupSnapshot(s: app.mcleaner.data.Settings) =
        s.toBackup().copy(language = ui.languageFlow.value.name, theme = ui.theme.value.name)

    val freezeManager = FreezeManager(
        privileged = access,
        currentUser = apps::currentUser,
        addFrozen = { settings.addFrozen(it) },
        removeFrozen = { settings.removeFrozen(it) },
    )

    val boost = BoostUseCase(
        privileged = access,
        loadApps = { apps.loadApps(light = true) },
        buildContext = ::boostContext,
        readFreeRamKb = stats::freeRamKb,
        totalCacheBytes = apps::totalCacheBytes,
        killBackground = { pkg ->
            appContext.getSystemService(ActivityManager::class.java).killBackgroundProcesses(pkg)
        },
        cacheCleaner = cacheCleaner,
        currentUser = apps::currentUser,
        externalRoot = android.os.Environment.getExternalStorageDirectory().path,
    )

    /** Apps in use now (busy, launcher, keyboard); null when the busy probe failed. */
    suspend fun appsInUse(): Set<String>? {
        val ctx = boostContext()
        return if (!ctx.busyKnown) null else ctx.busyPackages + setOfNotNull(ctx.launcherPackage, ctx.imePackage)
    }

    /** Apps the car depends on: never kept stopped or restricted, whatever a settings file lists. */
    suspend fun carProtectedPackages(): Set<String> = apps.carUsabilityPackages() + apps.freezeProtectedPackages()

    /** The same apps as [carProtectedPackages], each with why. */
    suspend fun carProtection(): Map<String, app.mcleaner.core.policy.ProtectReason> = apps.carProtection()

    /** «Без фона» may be applied to [pkg]: the same rule as the Maintenance screen. */
    suspend fun backgroundRestrictable(): (String) -> Boolean {
        val installed = apps.installedApps().associateBy { it.packageName }
        val s = settings.current()
        val protected = carProtectedPackages()
        return { pkg ->
            installed[pkg]?.let { a ->
                app.mcleaner.core.policy.BackgroundPolicy.canRestrict(
                    app.mcleaner.core.model.AppInfo(a.packageName, a.label, a.isSystem, false, null, null, false),
                    appContext.packageName, s.whitelist, protected,
                )
            } ?: false
        }
    }

    suspend fun boostContext(): BoostContext {
        val s = settings.current()
        val busy = apps.busyPackages()
        return BoostContext(
            whitelist = s.whitelist,
            stopGoogle = s.stopGoogle,
            foregroundPackage = null,
            launcherPackage = apps.launcherPackage(),
            imePackage = apps.imePackage(),
            selfPackage = appContext.packageName,
            busyPackages = busy.packages + apps.carUsabilityPackages(),
            busyKnown = busy.known,
            gentleTrim = s.gentleTrim,
        )
    }

    private companion object {
        /** Starting the helper takes a second or two; nobody waits longer for «Ускорить». */
        const val ROOT_BOOST_WAIT_MS = 8_000L
        const val REMOVE_SHIZUKU_DELAY_MS = 60_000L
    }
}
