package app.mcleaner.ui.apps

import app.mcleaner.core.i18n.tr
import app.mcleaner.core.junk.ProtectedCache
import androidx.compose.foundation.Image
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AddModerator
import androidx.compose.material.icons.outlined.Android
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mcleaner.core.model.AppInfo
import app.mcleaner.ui.common.Badge
import app.mcleaner.ui.common.BadgeKind
import app.mcleaner.ui.common.Formatters
import app.mcleaner.ui.common.MinTouch
import app.mcleaner.ui.common.PermissionPlate
import app.mcleaner.ui.common.SystemScreens
import app.mcleaner.ui.common.containerViewModel
import app.mcleaner.ui.common.SearchField
import app.mcleaner.ui.theme.Palette

@Composable
fun AppsScreen() {
    val vm = containerViewModel { AppsViewModel(it) }
    val ui by vm.ui.collectAsStateWithLifecycle()
    val whitelist by vm.whitelist.collectAsStateWithLifecycle()
    val access by vm.access.collectAsStateWithLifecycle()
    val full = access.ready
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    var selected by remember { mutableStateOf<AppInfo?>(null) }
    var uninstalling by remember { mutableStateOf<AppInfo?>(null) }
    val saved by vm.saved.collectAsStateWithLifecycle()
    // «Список» first, always: the tab is kept while MCleaner runs, a new start opens the list.
    var tab by rememberSaveable { mutableStateOf(AppsTab.LIST) }
    LaunchedEffect(tab) { if (tab == AppsTab.APK) vm.openSaved() else vm.closeSaved() }

    LaunchedEffect(ui.message) {
        ui.message?.let {
            snackbar.showSnackbar(it)
            vm.consumeMessage()
        }
    }
    LaunchedEffect(ui.unfrozen) {
        val app = ui.unfrozen ?: return@LaunchedEffect
        val r = snackbar.showSnackbar(tr("${app.label} разморожено", "${app.label} unfrozen"), actionLabel = tr("Открыть", "Open"), duration = androidx.compose.material3.SnackbarDuration.Long)
        if (r == androidx.compose.material3.SnackbarResult.ActionPerformed) vm.openApp(app)
        vm.consumeUnfrozen()
    }
    LaunchedEffect(full) { vm.onMode(full) }
    LaunchedEffect(ui.openDetails) {
        val pkg = ui.openDetails ?: return@LaunchedEffect
        vm.detailsOpened(pkg, SystemScreens.appDetails(context, pkg))
    }
    LaunchedEffect(ui.uninstallFor) {
        val pkg = ui.uninstallFor ?: return@LaunchedEffect
        vm.uninstallOpened(pkg, SystemScreens.uninstall(context, pkg))
    }
    // A search is for right now: leaving the tab or the app starts the next visit with the full list.
    DisposableEffect(Unit) {
        vm.screenShown()
        onDispose { vm.setQuery(""); vm.cancelDetails() }
    }
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_STOP) { vm.setQuery("") }
    // Back from the system app page (where the internal cache is cleared): show fresh numbers.
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) { vm.reloadIfStale(); vm.savedResumed() }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            AppsTabs(tab) { tab = it }
            when (tab) {
            AppsTab.APK -> saved?.let { st ->
                SavedApksPane(
                    state = st,
                    full = full,
                    canReinstall = vm::canReinstall,
                    onDelete = vm::deleteSaved,
                    onDeleteAll = vm::deleteAllSaved,
                    onInstall = vm::installSaved,
                    onGrantAccess = { SystemScreens.allFilesAccess(context) },
                    modifier = Modifier.weight(1f),
                )
            }
            AppsTab.ICONS -> app.mcleaner.ui.icons.LauncherIconsPane(Modifier.weight(1f))
            AppsTab.LIST -> {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(ui.sort == AppSort.NAME, { vm.setSort(AppSort.NAME) }, { Text(tr("По имени", "By name")) }, Modifier.heightIn(min = 48.dp))
                FilterChip(ui.sort == AppSort.CPU, { vm.setSort(AppSort.CPU) }, { Text(tr("По процессору", "By CPU")) }, Modifier.heightIn(min = 48.dp), enabled = full || ui.sort == AppSort.CPU)
                FilterChip(ui.sort == AppSort.MEMORY, { vm.setSort(AppSort.MEMORY) }, { Text(tr("По памяти", "By memory")) }, Modifier.heightIn(min = 48.dp))
                FilterChip(ui.sort == AppSort.CACHE, { vm.setSort(AppSort.CACHE) }, { Text(tr("По кэшу", "By cache")) }, Modifier.heightIn(min = 48.dp))
                FilterChip(ui.onlyRunning, { vm.setOnlyRunning(!ui.onlyRunning) }, { Text(tr("Только работающие", "Running only")) }, Modifier.heightIn(min = 48.dp), enabled = full || ui.onlyRunning)
                FilterChip(ui.hideSystem, { vm.setHideSystem(!ui.hideSystem) }, { Text(tr("Без системных", "No system apps")) }, Modifier.heightIn(min = 48.dp))
                SearchField(ui.query, vm::setQuery, Modifier.weight(1f))
                IconButton(onClick = vm::reload, enabled = !ui.loading, modifier = Modifier.size(MinTouch)) {
                    if (ui.loading) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 3.dp)
                    else Icon(Icons.Outlined.Refresh, contentDescription = tr("Обновить", "Refresh"))
                }
            }
            if (!vm.hasUsageAccess && !full) {
                PermissionPlate(tr("Чтобы видеть размер кэша, выдайте доступ к статистике.", "Grant usage access to see cache sizes."), tr("Выдать доступ", "Grant access")) {
                    SystemScreens.usageAccess(context)
                }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
                Spacer(Modifier.width(52.dp))
                Header(tr("Приложение", "App"), Modifier.weight(1f))
                Header(tr("ЦП", "CPU"), Modifier.width(80.dp))
                Header(tr("ОЗУ", "RAM"), Modifier.width(100.dp))
                Header(tr("Кэш", "Cache"), Modifier.width(100.dp))
                Spacer(Modifier.width(MinTouch + ACTION_WIDTH * 2 + 8.dp))
            }
            if (ui.loading && ui.apps.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            } else if (ui.visible.isEmpty() && ui.query.isNotBlank()) {
                Text(
                    tr("Ничего не найдено по «${ui.query.trim()}»", "Nothing found for «${ui.query.trim()}»"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(16.dp),
                )
            } else {
                val listState = androidx.compose.foundation.lazy.rememberLazyListState()
                // Keyed rows keep the first visible app in place; after a re-sort the leaders must be in view.
                LaunchedEffect(ui.sort, ui.onlyRunning, ui.hideSystem, ui.query) { listState.scrollToItem(0) }
                LazyColumn(Modifier.fillMaxSize(), state = listState) {
                    items(ui.visible, key = { it.packageName }) { app ->
                        AppRow(
                            app = app,
                            whitelisted = app.packageName in whitelist,
                            loadIcon = vm::icon,
                            canClose = full && vm.canClose(app),
                            busy = app.packageName in ui.busy,
                            onClose = { vm.stop(app) },
                            onCache = {
                                // An app with settings in its cache is never sent to the system page: its «Очистить кэш» would reset them.
                                if (full || ProtectedCache.covers(app.packageName)) vm.clearCache(app)
                                else SystemScreens.appDetails(context, app.packageName)
                            },
                            onClick = { selected = app },
                            onWhitelist = { vm.setWhitelisted(app, it) },
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
                    }
                }
            }
            }
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }

    ui.cacheStuck?.let { st ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = vm::dismissCacheStuck,
            title = { Text(tr("Кэш «${st.label}» не очистился", "«${st.label}» cache was not cleared")) },
            text = {
                Text(
                    (if (st.pageOpened) "" else tr("Системная карточка приложения на этой прошивке не открылась.\n\n", "The system app page did not open on this firmware.\n\n")) +
                        tr(
                            "Осталось ${Formatters.bytes(st.bytes)}. Это внутренний кэш: Android 9 разрешает чистить его у одного приложения только самой системе — ни ADB, ни Shizuku этого права не дают. MCleaner очистил то, что можно (внешний кэш).\n\n" +
                                "Что можно сделать:\n• карточка приложения → «Хранилище» → «Очистить кэш»;\n• «Очистка» → «Очистить кэш всех приложений» — сразу у всех, включая навигатор.",
                            "${Formatters.bytes(st.bytes)} left. This is the internal cache: Android 9 lets only the system clear it for a single app — neither ADB nor Shizuku have that right. MCleaner cleared what it can (the external cache).\n\n" +
                                "What you can do:\n• app page → Storage → Clear cache;\n• Cleanup → Clear cache of all apps — all at once, the navigator included.",
                        ),
                )
            },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = vm::dismissCacheStuck, modifier = Modifier.heightIn(min = MinTouch)) { Text(tr("Понятно", "OK")) }
            },
            dismissButton = {
                if (st.pageOpened) {
                    androidx.compose.material3.TextButton(
                        onClick = {
                            vm.dismissCacheStuck()
                            SystemScreens.appDetails(context, st.packageName)
                        },
                        modifier = Modifier.heightIn(min = MinTouch),
                    ) { Text(tr("Открыть карточку", "Open app page")) }
                }
            },
        )
    }

    selected?.let { picked ->
        // Fresh data: the app may have been closed or unfrozen since the sheet was opened.
        val app = ui.apps.firstOrNull { it.packageName == picked.packageName } ?: picked
        AppActionsSheet(
            app = app,
            full = full,
            whitelisted = app.packageName in whitelist,
            canStop = vm.canClose(app),
            canFreeze = vm.canFreeze(app),
            canUninstall = vm.uninstallVerdict(app).allowed && app.packageName !in ui.busy,
            onDismiss = { selected = null },
            onStop = { vm.stop(app) },
            onClearCache = { vm.clearCache(app) },
            onFreeze = { vm.freeze(app) },
            onUnfreeze = { vm.unfreeze(app, open = false) },
            onWhitelist = { vm.setWhitelisted(app, it) },
            onOpenSettings = { SystemScreens.appDetails(context, app.packageName) },
            onOpen = if (!app.isFrozen && context.packageManager.getLaunchIntentForPackage(app.packageName) != null) {
                { vm.openApp(app) }
            } else {
                null
            },
            onUnfreezeAndOpen = { vm.unfreeze(app, open = true) },
            onDiagnose = { vm.diagnose(app) },
            onSaveApk = { vm.saveApk(app) },
            onUninstall = { uninstalling = app },
        )
    }
    uninstalling?.let { app ->
        UninstallDialog(
            app = app,
            whitelisted = app.packageName in whitelist,
            full = full,
            onConfirm = { saveFirst ->
                uninstalling = null
                vm.uninstall(app, saveFirst, full)
            },
            onDismiss = { uninstalling = null },
        )
    }
    DiagDialogs(vm)
}

/** The three parts of «Приложения». */
enum class AppsTab(private val ru: String, private val en: String) {
    LIST("Список", "List"),
    APK("Сохранённые APK", "Saved APKs"),
    ICONS("Иконки лаунчера", "Launcher icons"),
    ;
    val title: String get() = tr(ru, en)
}

@Composable
private fun AppsTabs(selected: AppsTab, onSelect: (AppsTab) -> Unit) {
    androidx.compose.material3.PrimaryTabRow(
        selectedTabIndex = selected.ordinal,
        containerColor = androidx.compose.ui.graphics.Color.Transparent,
        modifier = Modifier.fillMaxWidth(),
    ) {
        AppsTab.entries.forEach { t ->
            androidx.compose.material3.Tab(
                selected = t == selected,
                onClick = { onSelect(t) },
                modifier = Modifier.heightIn(min = MinTouch),
                text = { Text(t.title, fontSize = 17.sp) },
            )
        }
    }
}

/** The app «Диагностика» dialog and its reports: on the apps screen and on the «Диагностика» screen. */
@Composable
fun DiagDialogs(vm: AppsViewModel) {
    val diag by vm.diag.collectAsStateWithLifecycle()
    var sharing by remember { mutableStateOf<app.mcleaner.domain.DiagReports.Report?>(null) }
    val save = rememberReportSaver()
    val reportActions = ReportActions(vm::runDiagnosis, vm::openReport, { sharing = it }, save)
    diag?.let { DiagnosticsDialog(it, vm::closeDiag, reportActions) }
    val open by vm.openReport.collectAsStateWithLifecycle()
    open?.let { ReportViewer(it, labelOf = { pkg -> vm.ui.value.apps.firstOrNull { a -> a.packageName == pkg }?.label ?: pkg }, onClose = vm::closeReport, actions = reportActions) }
    sharing?.let { r -> ReportShareDialog(r) { sharing = null } }
}

@Composable
private fun Header(text: String, modifier: Modifier) {
    Text(text, modifier = modifier, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 15.sp)
}

@Composable
private fun AppRow(
    app: AppInfo,
    whitelisted: Boolean,
    loadIcon: suspend (String) -> ImageBitmap?,
    canClose: Boolean,
    busy: Boolean,
    onClose: () -> Unit,
    onCache: () -> Unit,
    onClick: () -> Unit,
    onWhitelist: (Boolean) -> Unit,
) {
    val icon by produceState<ImageBitmap?>(null, app.packageName) { value = loadIcon(app.packageName) }
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).heightIn(min = 64.dp).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
            val bmp = icon
            if (bmp != null) Image(bmp, contentDescription = null, Modifier.size(40.dp))
            else Icon(Icons.Outlined.Android, contentDescription = null)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(app.label, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                if (app.isSystem) Badge(tr("системное", "system"), BadgeKind.WARN)
                if (whitelisted) Badge(tr("в белом списке", "whitelisted"), BadgeKind.GOOD)
                if (app.isFrozen) Badge(tr("заморожено", "frozen"), BadgeKind.INFO)
            }
            // The system name: two apps or services may share a label («Настройки», «Карты»).
            Text(app.packageName, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Text(app.cpuPercent?.let(Formatters::percent) ?: "—", Modifier.width(80.dp))
        Text(app.pssKb?.let(Formatters::kb) ?: "—", Modifier.width(100.dp))
        Text(app.cacheBytes?.let(Formatters::bytes) ?: "—", Modifier.width(100.dp))
        IconButton(onClick = { onWhitelist(!whitelisted) }, modifier = Modifier.size(MinTouch)) {
            Icon(
                if (whitelisted) Icons.Outlined.VerifiedUser else Icons.Outlined.AddModerator,
                contentDescription = if (whitelisted) tr("Убрать из белого списка", "Remove from whitelist") else tr("В белый список", "Add to whitelist"),
                tint = if (whitelisted) Palette.Good else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        OutlinedButton(onClick = onClose, enabled = canClose && !busy, modifier = Modifier.width(ACTION_WIDTH).heightIn(min = 48.dp)) {
            Text(tr("Закрыть", "Close"), fontSize = 15.sp, maxLines = 1)
        }
        Spacer(Modifier.width(8.dp))
        OutlinedButton(onClick = onCache, enabled = !busy, modifier = Modifier.width(ACTION_WIDTH).heightIn(min = 48.dp)) {
            Text(tr("Кэш", "Cache"), fontSize = 15.sp, maxLines = 1)
        }
    }
}

private val ACTION_WIDTH = 120.dp
