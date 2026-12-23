package app.mcleaner.ui.overview

import androidx.lifecycle.repeatOnLifecycle

import app.mcleaner.core.i18n.tr
import app.mcleaner.core.parse.ProcessNames
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.RocketLaunch
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mcleaner.ui.common.Badge
import app.mcleaner.ui.common.BadgeKind
import app.mcleaner.ui.common.Formatters
import app.mcleaner.ui.common.PrimaryButton
import app.mcleaner.ui.common.StatCard
import app.mcleaner.ui.common.MinTouch
import app.mcleaner.ui.common.containerViewModel
import app.mcleaner.ui.common.ramColor
import app.mcleaner.ui.common.title
import app.mcleaner.ui.theme.Palette

@Composable
fun OverviewScreen() {
    val vm = containerViewModel { OverviewViewModel(it) }
    val stats by vm.stats.collectAsStateWithLifecycle()
    val ui by vm.ui.collectAsStateWithLifecycle()
    val access by vm.access.collectAsStateWithLifecycle()
    val full = access.ready
    var showHistory by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
    if (showHistory) HistoryDialog(app.mcleaner.ui.common.container().history) { showHistory = false }
    var showPreview by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
    if (showPreview) BoostPreviewDialog(ui) { showPreview = false }
    var chosen by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(OverviewSort.CPU) }
    // Without full mode only the cache is known: show that instead of an empty processor list.
    val sort = if (full) chosen else OverviewSort.CACHE
    if (full) {
        // Only while the screen is in front: the head unit keeps MCleaner in the background most of the time.
        val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
        androidx.compose.runtime.LaunchedEffect(lifecycle) {
            lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
                while (true) {
                    vm.loadCpu()
                    kotlinx.coroutines.delay(10_000)
                }
            }
        }
    }
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) { vm.refresh() }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(tr("Состояние магнитолы", "Head unit status"), style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(
                    if (full) Icons.Outlined.VerifiedUser else Icons.Outlined.WarningAmber,
                    contentDescription = null,
                    tint = if (full) Palette.Good else Palette.Warn,
                    modifier = Modifier.size(20.dp),
                )
                Badge(access.title(), if (full) BadgeKind.GOOD else BadgeKind.WARN)
            }
        }

        ShizukuQuestion(app.mcleaner.ui.common.container(), access)

        val s = stats
        Row(Modifier.fillMaxWidth().height(androidx.compose.foundation.layout.IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            val ram = s?.ram
            val ramFraction = ram?.let { it.usedKb.toFloat() / it.totalKb } ?: 0f
            StatCard(
                label = tr("Оперативная память", "Memory (RAM)"),
                value = ram?.let { Formatters.usedOfTotal(it.usedKb * 1024, it.totalKb * 1024) } ?: "—",
                progress = ram?.let { ramFraction },
                barColor = ramColor(ramFraction),
                caption = ram?.let { tr("Свободно ${Formatters.kb(it.availableKb)} · ${(ramFraction * 100).toInt()}%", "Free ${Formatters.kb(it.availableKb)} · ${(ramFraction * 100).toInt()}%") } ?: tr("Загрузка…", "Loading…"),
                modifier = Modifier.weight(1f).fillMaxHeight(),
            )
            val used = s?.let { it.storageTotalBytes - it.storageFreeBytes }
            StatCard(
                label = tr("Накопитель", "Storage"),
                value = s?.let { Formatters.usedOfTotal(used!!, it.storageTotalBytes) } ?: "—",
                progress = s?.let { used!!.toFloat() / it.storageTotalBytes.coerceAtLeast(1) },
                barColor = MaterialTheme.colorScheme.primary,
                caption = s?.let { tr("Свободно ${Formatters.bytes(it.storageFreeBytes)}", "Free ${Formatters.bytes(it.storageFreeBytes)}") } ?: tr("Загрузка…", "Loading…"),
                modifier = Modifier.weight(1f).fillMaxHeight(),
            )
            StatCard(
                label = tr("Процессор", "CPU"),
                value = s?.cpuPercent?.let { "$it%" } ?: "—",
                progress = s?.cpuPercent?.let { it / 100f },
                barColor = ramColor((s?.cpuPercent ?: 0) / 100f),
                caption = listOfNotNull(
                    s?.tempC?.let { tr("Температура $it °C", "Temperature $it °C") },
                    if (s?.cpuPercent == null) (if (full) tr("Измеряю…", "Measuring…") else tr("Нагрузка — в полном режиме", "Load — in full mode")) else null,
                ).joinToString(" · ").ifEmpty { " " },
                modifier = Modifier.weight(1f).fillMaxHeight(),
            )
            if (full) CoresCard(s?.corePercents, Modifier.weight(1f).fillMaxHeight())
        }

        Row(Modifier.fillMaxWidth().heightIn(min = 220.dp).height(androidx.compose.foundation.layout.IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(
                Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surface).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        when (sort) {
                            OverviewSort.CPU -> tr("Больше всего грузят процессор", "Top processor users")
                            OverviewSort.MEMORY -> tr("Больше всего памяти", "Top memory users")
                            OverviewSort.CACHE -> tr("Больше всего кэша", "Largest cache")
                        },
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 16.sp,
                        modifier = Modifier.weight(1f),
                    )
                    androidx.compose.material3.FilterChip(sort == OverviewSort.CPU, { chosen = OverviewSort.CPU }, { Text(tr("Процессор", "Processor")) }, Modifier.heightIn(min = 40.dp), enabled = full)
                    androidx.compose.material3.FilterChip(sort == OverviewSort.MEMORY, { chosen = OverviewSort.MEMORY }, { Text(tr("Память", "Memory")) }, Modifier.heightIn(min = 40.dp), enabled = full)
                    androidx.compose.material3.FilterChip(sort == OverviewSort.CACHE, { chosen = OverviewSort.CACHE }, { Text(tr("Кэш", "Cache")) }, Modifier.heightIn(min = 40.dp))
                }
                TopTable(ui, sort, full)
            }
            Column(
                Modifier.width(300.dp).fillMaxHeight(),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                PrimaryButton(
                    text = if (ui.boosting) tr("Ускоряю…", "Boosting…") else tr("Ускорить", "Boost"),
                    onClick = vm::boost,
                    enabled = !ui.boosting,
                    modifier = Modifier.fillMaxWidth(),
                    icon = {
                        if (ui.boosting) {
                            CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 3.dp)
                        } else {
                            Icon(Icons.Outlined.RocketLaunch, contentDescription = null)
                        }
                    },
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    boostPreview(full, ui),
                    color = if (full && !ui.busyKnown) Palette.Warn else MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    fontSize = 16.sp,
                )
                if (full && ui.loaded) {
                    androidx.compose.material3.TextButton(
                        onClick = { showPreview = true },
                        modifier = Modifier.heightIn(min = app.mcleaner.ui.common.MinTouch),
                    ) { Text(tr("Подробнее", "Details")) }
                }
                androidx.compose.material3.TextButton(
                    onClick = { showHistory = true },
                    modifier = Modifier.heightIn(min = app.mcleaner.ui.common.MinTouch),
                ) { Text(tr("История", "History")) }
            }
        }
    }

    ui.report?.let { r ->
        AlertDialog(
            onDismissRequest = vm::dismissReport,
            confirmButton = { TextButton(onClick = vm::dismissReport) { Text(tr("Готово", "Done")) } },
            title = { Text(tr("Готово", "Done")) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(tr("Освобождено ${Formatters.kb(r.freedRamKb)} оперативной памяти", "Freed ${Formatters.kb(r.freedRamKb)} of RAM"))
                    if (r.fullMode) Text(tr("Очищено ${Formatters.bytes(r.freedCacheBytes)} кэша", "Cleared ${Formatters.bytes(r.freedCacheBytes)} of cache"))
                    Text(tr("Остановлено приложений: ${r.stopped}", "Apps stopped: ${r.stopped}"))
                    if (r.trimmed > 0) Text(tr("Попросили освободить память, не останавливая: ${r.trimmed}", "Asked to free memory without stopping: ${r.trimmed}"))
                    if (r.failed.isNotEmpty()) Text(tr("Не удалось остановить: ${r.failed.size}", "Could not stop: ${r.failed.size}"), color = Palette.Warn)
                    if (r.protectionUnavailable) {
                        Text(
                            tr("Не удалось проверить, какие приложения сейчас играют или ведут маршрут, поэтому приложения не останавливались — только очищен кэш.", "Could not check which apps are playing audio or navigating, so no apps were stopped — only cache was cleared."),
                            color = Palette.Warn,
                        )
                    }
                    if (!r.fullMode) {
                        Text(tr("Для полного эффекта включите полный режим в настройках.", "For the full effect, turn on the full mode in Settings."), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            },
        )
    }
}

/**
 * Processor, memory and cache side by side; the chips only change the order. The processor column covers
 * every process (apps and the system's own: logd, kworker…), as a share of all cores.
 */
@Composable
private fun TopTable(ui: OverviewUi, sort: OverviewSort, full: Boolean) {
    val rows = OverviewRows.build(ui.apps, ui.cpu?.top, sort, TABLE_ROWS)
    val hint = MaterialTheme.colorScheme.onSurfaceVariant
    Row(Modifier.fillMaxWidth()) {
        Text(tr("Приложение или процесс", "App or process"), color = hint, fontSize = 13.sp, modifier = Modifier.weight(1f))
        Text(tr("ЦП", "CPU"), color = hint, fontSize = 13.sp, textAlign = TextAlign.End, modifier = Modifier.width(80.dp))
        Text(tr("ОЗУ", "RAM"), color = hint, fontSize = 13.sp, textAlign = TextAlign.End, modifier = Modifier.width(100.dp))
        Text(tr("Кэш", "Cache"), color = hint, fontSize = 13.sp, textAlign = TextAlign.End, modifier = Modifier.width(100.dp))
    }
    when {
        !ui.loaded -> Text(tr("Загрузка…", "Loading…"), color = hint)
        rows.isEmpty() -> Text(if (sort == OverviewSort.CACHE) tr("Кэша нет или нет доступа к статистике", "No cache or no usage access") else tr("Нет данных", "No data"), color = hint)
    }
    rows.forEach { r ->
        Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            val pkg = r.packageName
            val name = when {
                pkg == "android" -> tr("Система Android", "Android System")
                pkg != null -> ui.apps.firstOrNull { it.packageName == pkg }?.label ?: ui.cpuLabels[pkg] ?: pkg
                else -> ProcessNames.friendly(r.key) ?: r.key
            }
            val real = when {
                pkg == "android" -> "system_server"
                pkg != null && r.listedAs != null -> tr("$pkg · в списке процессов — ${r.listedAs}", "$pkg · listed as ${r.listedAs}")
                pkg != null -> pkg
                else -> tr("${r.key} · служба системы", "${r.key} · system process")
            }
            // The real name in small print on the same line: eight rows fit without scrolling.
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 360.dp))
                if (real != name) {
                    Text(real, color = hint, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 10.dp))
                }
            }
            Text(r.cpu?.let(Formatters::percent) ?: "—", textAlign = TextAlign.End, modifier = Modifier.width(80.dp))
            Text(r.memKb?.let(Formatters::kb) ?: "—", textAlign = TextAlign.End, modifier = Modifier.width(100.dp))
            Text(r.cacheBytes?.let(Formatters::bytes) ?: "—", textAlign = TextAlign.End, modifier = Modifier.width(100.dp))
        }
    }
    if (!full) {
        Text(tr("Процессор и память видны в полном режиме", "Processor and memory are shown in full mode"), color = hint, fontSize = 13.sp)
    } else {
        ui.cpu?.total?.let { t ->
            Text(
                tr(
                    "ЦП всего ${Formatters.percent(t.total)}: программы ${Formatters.percent(t.user)}, ядро системы ${Formatters.percent(t.kernel)}, ожидание накопителя ${Formatters.percent(t.iowait)} — среднее за полминуты; плитка вверху — за секунду.",
                    "CPU total ${Formatters.percent(t.total)}: programs ${Formatters.percent(t.user)}, system kernel ${Formatters.percent(t.kernel)}, waiting for storage ${Formatters.percent(t.iowait)} — average over half a minute; the tile above covers one second.",
                ),
                color = hint,
                fontSize = 13.sp,
            )
        }
    }
}

/** One bar per core, numbered as in «Диагностика»: whether one core is stuck at the top while the others are idle. */
@Composable
private fun CoresCard(measured: List<Int?>?, modifier: Modifier) {
    // Before the first measurement (and after each return to the screen) the bars are already there with «—»: nothing must jump.
    var count by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableIntStateOf(Runtime.getRuntime().availableProcessors()) }
    androidx.compose.runtime.LaunchedEffect(measured?.size) { measured?.let { count = maxOf(count, it.size) } }
    val hint = MaterialTheme.colorScheme.onSurfaceVariant
    Column(
        modifier.clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surface).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(tr("Ядра", "Cores"), color = hint, fontSize = 16.sp)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            for (column in app.mcleaner.core.cpu.CoreColumns.of(count)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    for (i in column) {
                        val v = measured?.getOrNull(i)
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("$i", color = hint, fontSize = 14.sp, lineHeight = 18.sp)
                            androidx.compose.material3.LinearProgressIndicator(
                                progress = { (v ?: 0) / 100f },
                                modifier = Modifier.weight(1f).height(8.dp).clip(RoundedCornerShape(4.dp)),
                                color = ramColor((v ?: 0) / 100f),
                                trackColor = MaterialTheme.colorScheme.surfaceVariant,
                                drawStopIndicator = {},
                                gapSize = 0.dp,
                            )
                            Text(
                                v?.let { "$it%" } ?: if (measured == null) "—" else tr("выкл", "off"),
                                Modifier.width(42.dp), textAlign = TextAlign.End, fontSize = 14.sp, lineHeight = 18.sp, maxLines = 1,
                            )
                        }
                    }
                }
            }
        }
    }
}

private const val TABLE_ROWS = 8
