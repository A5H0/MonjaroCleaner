package app.mcleaner.ui.diagnostics

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Android
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mcleaner.core.i18n.tr
import app.mcleaner.core.model.AppInfo
import app.mcleaner.privileged.ShizukuState
import app.mcleaner.ui.apps.AppsViewModel
import app.mcleaner.ui.apps.DiagDialogs
import app.mcleaner.ui.common.Formatters
import app.mcleaner.ui.common.MinTouch
import app.mcleaner.ui.common.SearchField
import app.mcleaner.ui.common.containerViewModel

/**
 * «Диагностика» as its own section: pick an app to diagnose and see the newest saved reports. Shares [AppsViewModel] (and so its state) with the apps screen.
 */
@Composable
fun DiagnosticsScreen() {
    val vm = containerViewModel { AppsViewModel(it) }
    val ui by vm.ui.collectAsStateWithLifecycle()
    val shizuku by vm.shizuku.collectAsStateWithLifecycle()
    val full = shizuku == ShizukuState.READY
    val reports by vm.reports.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var query by remember { mutableStateOf("") }
    var sort by rememberSaveable { mutableStateOf(DiagSort.CPU) }

    LaunchedEffect(ui.message) {
        ui.message?.let {
            snackbar.showSnackbar(it)
            vm.consumeMessage()
        }
    }
    LaunchedEffect(full) {
        vm.onMode(full)
        vm.refreshDiagScreen()
    }
    DisposableEffect(Unit) {
        vm.diagScreenShown(true)
        onDispose { vm.diagScreenShown(false) }
    }
    val labelOf: (String) -> String = { pkg -> ui.apps.firstOrNull { it.packageName == pkg }?.label ?: pkg }

    val tabs = containerViewModel { DiagTabsViewModel(it) }
    val tab by tabs.tab.collectAsStateWithLifecycle()
    LifecycleStartEffect(Unit) {
        tabs.screenVisible(true)
        onStopOrDispose { tabs.screenVisible(false) }
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DiagChip(tab == DiagTab.APPS, tr("Приложения", "Apps")) { tabs.setTab(DiagTab.APPS) }
                DiagChip(tab == DiagTab.CPU, tr("Процессор", "CPU")) { tabs.setTab(DiagTab.CPU) }
                DiagChip(tab == DiagTab.TRAFFIC, tr("Трафик", "Traffic")) { tabs.setTab(DiagTab.TRAFFIC) }
                DiagChip(tab == DiagTab.CRASHES, tr("Сбои", "Crashes")) { tabs.setTab(DiagTab.CRASHES) }
                DiagChip(tab == DiagTab.SYSLOG, tr("Логи системы", "System logs")) { tabs.setTab(DiagTab.SYSLOG) }
            }
            Box(Modifier.weight(1f)) {
                when {
                    tab == DiagTab.APPS -> AppsTab(vm, full, query, { query = it }, sort, { sort = it }, reports, labelOf)
                    !full -> DiagCard(Modifier.fillMaxSize()) { DiagHint(tr("Диагностике нужен Shizuku.", "Diagnostics needs Shizuku.")) }
                    tab == DiagTab.CPU -> CpuTab(tabs, vm)
                    tab == DiagTab.TRAFFIC -> TrafficTab(tabs, vm)
                    tab == DiagTab.CRASHES -> CrashesTab(tabs, vm)
                    tab == DiagTab.SYSLOG -> SysLogTab(tabs)
                }
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }

    DiagDialogs(vm)
}

/** «Приложения»: the screen as it was before the tabs — pick an app to diagnose, newest saved reports. */
@Composable
private fun AppsTab(
    vm: AppsViewModel,
    full: Boolean,
    query: String,
    onQuery: (String) -> Unit,
    sort: DiagSort,
    onSort: (DiagSort) -> Unit,
    reports: List<app.mcleaner.domain.DiagReports.Report>,
    labelOf: (String) -> String,
) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    run {
        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            // Left: the app to diagnose.
            DiagCard(Modifier.weight(1f).fillMaxHeight()) {
                DiagTitle(tr("Проверить приложение", "Check an app"))
                SearchField(query, onQuery, Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(sort == DiagSort.CPU, { onSort(DiagSort.CPU) }, { Text(tr("По процессору", "By CPU")) }, Modifier.heightIn(min = 48.dp))
                    FilterChip(sort == DiagSort.NAME, { onSort(DiagSort.NAME) }, { Text(tr("По имени", "By name")) }, Modifier.heightIn(min = 48.dp))
                }
                val shown = remember(ui.apps, query, sort) { DiagAppList.shown(ui.apps, query, sort) }
                when {
                    !full -> DiagHint(tr("Диагностике нужен Shizuku.", "Diagnostics needs Shizuku."))
                    ui.loading && ui.apps.isEmpty() -> DiagHint(tr("Загружаю список приложений…", "Loading apps…"))
                    shown.isEmpty() -> DiagHint(tr("Ничего не найдено", "Nothing found"))
                    else -> {
                        val listState = rememberLazyListState()
                        LaunchedEffect(sort, query) { listState.scrollToItem(0) }
                        LazyColumn(Modifier.weight(1f), state = listState) {
                            items(shown, key = { it.packageName }) { app -> AppPick(app, vm::icon) { vm.diagnose(app) } }
                        }
                    }
                }
            }
            // Right: reports saved before.
            DiagCard(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState())) {
                DiagTitle(tr("Недавние отчёты", "Recent reports"))
                if (reports.isEmpty()) DiagHint(tr("Пока нет. Отчёт сохраняется в /sdcard/MCleaner/diag после каждой диагностики.", "None yet. A report goes to /sdcard/MCleaner/diag after each diagnosis."))
                reports.forEach { r ->
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { vm.openReport(r) }.heightIn(min = MinTouch).padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(labelOf(r.packageName), Modifier.weight(1f), fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(r.time, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

@Composable
private fun AppPick(app: AppInfo, loadIcon: suspend (String) -> ImageBitmap?, onClick: () -> Unit) {
    val icon by produceState<ImageBitmap?>(null, app.packageName) { value = loadIcon(app.packageName) }
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable(onClick = onClick).heightIn(min = 56.dp).padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(36.dp), contentAlignment = Alignment.Center) {
            val bmp = icon
            if (bmp != null) Image(bmp, contentDescription = null, Modifier.size(36.dp)) else Icon(Icons.Outlined.Android, contentDescription = null)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(app.label, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(app.packageName, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Text(
            app.cpuPercent?.let(Formatters::percent) ?: "—",
            Modifier.padding(start = 8.dp),
            fontSize = 14.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
