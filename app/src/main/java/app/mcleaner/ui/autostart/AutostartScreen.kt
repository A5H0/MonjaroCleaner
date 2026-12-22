package app.mcleaner.ui.autostart

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mcleaner.core.autostart.AutostartApp
import app.mcleaner.core.autostart.AutostartState
import app.mcleaner.core.autostart.StartReason
import app.mcleaner.core.i18n.tr
import app.mcleaner.ui.common.Badge
import app.mcleaner.ui.common.BadgeKind
import app.mcleaner.ui.common.MinTouch
import app.mcleaner.ui.common.containerViewModel
import app.mcleaner.ui.theme.Palette

@Composable
fun AutostartScreen() {
    val vm = containerViewModel { AutostartViewModel(it) }
    val ui by vm.ui.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle(null)
    val access by vm.access.collectAsStateWithLifecycle()
    val full = access.ready
    val off = settings?.noAutostart.orEmpty()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(ui.message) {
        ui.message?.let {
            snackbar.showSnackbar(it)
            vm.consumeMessage()
        }
    }
    LaunchedEffect(ui.allowed) {
        val app = ui.allowed ?: return@LaunchedEffect
        val r = snackbar.showSnackbar(
            tr("${app.label}: разрешено. Сейчас оно остановлено — откройте его один раз, и со следующего включения оно будет запускаться само.", "${app.label}: allowed. It is stopped now — open it once and it will start with the unit from the next boot."),
            actionLabel = tr("Открыть", "Open"),
            duration = SnackbarDuration.Long,
        )
        if (r == SnackbarResult.ActionPerformed) vm.open(app)
        vm.consumeAllowed()
    }
    LaunchedEffect(full) { vm.refresh() }

    val shown = AutostartList.visible(ui.apps, ui.reasons, ui.sort, ui.query, ui.showSystem) { vm.canToggle(it) || it.packageName in off }
    // As in «Приложения»: a search is for right now.
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { vm.setQuery("") } }
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Card {
                Text(tr("Автозапуск", "Autostart"), style = MaterialTheme.typography.titleMedium)
                Text(
                    tr(
                        "Приложения, которые умеют запускаться сами при включении магнитолы. Если выключить «Запускать при включении», MCleaner остановит приложение: остановленным Android не присылает сигналов о старте. " +
                            "Откроете его сами — оно снова сможет запуститься, поэтому после каждого включения MCleaner останавливает его ещё раз. «Ускорить» и «Закрыть» тоже оставляют приложение остановленным до открытия.",
                        "Apps that can start on their own when the head unit turns on. Turning «Start with the unit» off makes MCleaner stop the app: Android sends no start signals to stopped apps. " +
                            "If you open it yourself it can start again, so MCleaner stops it again after every start. Boost and Close also leave an app stopped until it is opened.",
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    when (val t = ui.selfTrigger) {
                        null -> tr("MCleaner в это включение запустился, только когда его открыли.", "In this boot MCleaner started only when it was opened.")
                        "WIDGET" -> tr("MCleaner в это включение запустился сам — от виджета на рабочем столе.", "In this boot MCleaner started on its own — from the home-screen widget.")
                        else -> tr("MCleaner в это включение запустился сам (сигнал $t).", "In this boot MCleaner started on its own (signal $t).")
                    },
                    color = if (ui.selfTrigger == null) Palette.Warn else Palette.Good,
                )
                if (ui.selfTrigger == null) {
                    Text(
                        tr(
                            "Самый надёжный способ запускать MCleaner с магнитолой — поставить его виджет на рабочий стол: Android обновляет виджеты при включении, даже если прошивка остановила приложение.",
                            "The most reliable way to start MCleaner with the unit is its home-screen widget: Android updates widgets at boot even when the firmware has stopped the app.",
                        ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                ui.fromRecordUptimeMs?.let { up ->
                    Text(
                        tr(
                            "Системный журнал уже перезаписан — показано по снимку MCleaner, сделанному через ${up / 60_000} мин после включения.",
                            "The system log has been overwritten — shown from MCleaner's snapshot taken ${up / 60_000} min after the start.",
                        ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (!full) Text(tr("Как запустились приложения и выключение автозапуска — в полном режиме.", "How apps started and turning autostart off need full mode."), color = Palette.Warn)
                else if (!ui.loading && !ui.logCoversBoot) {
                    Text(
                        tr(
                            "Системный журнал уже не помнит момент включения — как запустились приложения, неизвестно. Точнее всего это видно в первые минуты после включения.",
                            "The system log no longer reaches back to the boot — how apps started is unknown. It is most accurate in the first minutes after the unit starts.",
                        ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    FilterChip(ui.sort == AutostartSort.NAME, { vm.setSort(AutostartSort.NAME) }, { Text(tr("По имени", "By name")) }, Modifier.heightIn(min = 48.dp))
                    FilterChip(ui.sort == AutostartSort.STATE, { vm.setSort(AutostartSort.STATE) }, { Text(tr("По состоянию", "By state")) }, Modifier.heightIn(min = 48.dp))
                    FilterChip(ui.sort == AutostartSort.REASON, { vm.setSort(AutostartSort.REASON) }, { Text(tr("Как запустилось", "How it started")) }, Modifier.heightIn(min = 48.dp))
                    FilterChip(ui.sort == AutostartSort.TOGGLE, { vm.setSort(AutostartSort.TOGGLE) }, { Text(tr("С тумблером", "With a switch")) }, Modifier.heightIn(min = 48.dp))
                    app.mcleaner.ui.common.SearchField(ui.query, vm::setQuery, Modifier.weight(1f))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    FilterChip(!ui.showSystem, { vm.setShowSystem(false) }, { Text(tr("Сторонние", "Third-party")) }, Modifier.heightIn(min = 48.dp))
                    FilterChip(ui.showSystem, { vm.setShowSystem(true) }, { Text(tr("Все, вместе с системными", "All, with system")) }, Modifier.heightIn(min = 48.dp))
                    TextButton(onClick = vm::refresh, enabled = !ui.loading, modifier = Modifier.heightIn(min = MinTouch)) { Text(if (ui.loading) tr("Обновляю…", "Refreshing…") else tr("Обновить", "Refresh")) }
                }
            }
            Card {
                if (ui.loading && shown.isEmpty()) Text(tr("Загрузка…", "Loading…"), color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (!ui.loading && shown.isEmpty()) {
                    Text(
                        if (ui.query.isNotBlank()) tr("Ничего не найдено по «${ui.query.trim()}»", "Nothing found for «${ui.query.trim()}»")
                        else tr("Приложений с автозапуском нет", "No apps with autostart"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                shown.forEachIndexed { i, app ->
                    if (i > 0) HorizontalDivider()
                    AppRow(app, ui, off, full, vm)
                }
            }
            if (ui.history.isNotEmpty()) Card {
                Text(tr("Прошлые включения", "Earlier boots"), style = MaterialTheme.typography.titleMedium)
                Text(
                    tr("MCleaner сохраняет, кто как запустился, в свой файл — системный журнал магнитолы перезаписывается за минуты.", "MCleaner saves how apps started to its own file — the head unit's system log is overwritten within minutes."),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val names = ui.apps.associate { it.packageName to it }
                ui.history.forEach { rec -> HistoryRow(rec, ui.labels, names.keys.filter { names[it]?.isSystem == false || ui.showSystem }.toSet()) }
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }
}

@Composable
private fun AppRow(app: AutostartApp, ui: AutostartUi, off: Set<String>, full: Boolean, vm: AutostartViewModel) {
    val wanted = app.packageName !in off
    // A protected app listed earlier (or from a settings file) can still be switched back on.
    val toggle = vm.canToggle(app) || !wanted
    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(app.label, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                when (app.state) {
                    AutostartState.WILL_START -> Badge(tr("запустится при включении", "starts with the unit"), BadgeKind.GOOD)
                    AutostartState.STOPPED -> Badge(tr("остановлено — не запустится", "stopped — will not start"), BadgeKind.INFO)
                    AutostartState.FROZEN -> Badge(tr("заморожено", "frozen"), BadgeKind.INFO)
                    AutostartState.RECEIVER_OFF -> Badge(tr("сигнал включения не ловит", "ignores the boot signal"), BadgeKind.INFO)
                }
                if (app.isSystem) Badge(tr("системное", "system"), BadgeKind.WARN)
            }
            Text(
                app.packageName + (if (app.onlyLibrary) tr(" · только служебный запуск (фоновые задачи)", " · background-jobs start only") else ""),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 13.sp,
            )
            Text(reasonText(ui.reasons[app.packageName], ui.labels), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 14.sp)
            if (!toggle) vm.protection(app)?.let { why ->
                Text(protectionText(why), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
            }
            if (toggle && wanted && app.state == AutostartState.RECEIVER_OFF) {
                Text(
                    tr(
                        "Сигнал о включении сейчас выключен (его выключает само приложение или прошивка), но оно может запуститься от других сигналов — Bluetooth, смены времени, сети. Выключите тумблер, чтобы оно оставалось остановленным.",
                        "The boot signal is off for now (the app itself or the firmware turned it off), but it can still start on other signals — Bluetooth, time change, network. Turn the switch off to keep it stopped.",
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp,
                )
            }
            if (toggle && wanted && app.state == AutostartState.STOPPED) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(tr("Остановлено (например, «Ускорить») — не запустится, пока его не откроют.", "Stopped (e.g. by Boost) — will not start until it is opened."), color = Palette.Warn, fontSize = 14.sp, modifier = Modifier.weight(1f, fill = false))
                    TextButton(onClick = { vm.open(app) }, modifier = Modifier.heightIn(min = MinTouch)) { Text(tr("Открыть", "Open")) }
                }
            }
        }
        if (toggle) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Switch(checked = wanted, onCheckedChange = { vm.setAutostart(app, it) }, enabled = full)
                Text(tr("Запускать\nпри включении", "Start with\nthe unit"), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** Why there is no switch: Android 9 turns the service off for good when the app is force-stopped. */
private fun protectionText(why: app.mcleaner.core.policy.ProtectReason): String = when (why) {
    app.mcleaner.core.policy.ProtectReason.ACCESSIBILITY -> tr(
        "Без тумблера: у приложения включена служба спецвозможностей — остановка выключила бы её насовсем, пока её не включат вручную.",
        "No switch: the app has an accessibility service on — stopping the app would turn it off until it is switched on again by hand.",
    )
    app.mcleaner.core.policy.ProtectReason.NOTIFICATIONS -> tr(
        "Без тумблера: у приложения есть доступ к уведомлениям — остановка его бы отключила.",
        "No switch: the app has notification access — stopping it would cut that off.",
    )
    app.mcleaner.core.policy.ProtectReason.WALLPAPER -> tr("Без тумблера: это живые обои на экране.", "No switch: it is the live wallpaper on screen.")
    app.mcleaner.core.policy.ProtectReason.LAUNCHER -> tr("Без тумблера: это лаунчер (главный экран).", "No switch: it is a launcher (home screen).")
    app.mcleaner.core.policy.ProtectReason.KEYBOARD -> tr("Без тумблера: это клавиатура.", "No switch: it is the keyboard.")
}

@Composable
private fun HistoryRow(rec: app.mcleaner.core.autostart.BootRecord, labels: Map<String, String>, shownPackages: Set<String>) {
    val date = app.mcleaner.ui.common.Formatters.dateTime(rec.wallMs)
    val selfText = when (rec.selfTrigger) {
        null -> tr("MCleaner открыт вручную", "MCleaner opened by hand")
        "WIDGET" -> tr("MCleaner — от виджета", "MCleaner via widget")
        else -> tr("MCleaner — сам (${rec.selfTrigger})", "MCleaner on its own (${rec.selfTrigger})")
    }
    val byReason = rec.reasons.filterKeys { it in shownPackages }.entries.groupBy({ it.value }, { labels[it.key] ?: it.key })
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        val n = app.mcleaner.core.policy.StartupGate.shownBoot(rec.boot)
        Text(tr("Включение ${n ?: "?"} · $date · $selfText", "Boot ${n ?: "?"} · $date · $selfText"))
        if (!rec.coversBoot) Text(tr("журнал к снимку уже не помнил момент включения", "the log no longer reached the start at snapshot time"), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
        byReason.entries.sortedBy { app.mcleaner.core.autostart.AutostartHistory.key(it.key) }.forEach { (reason, apps) ->
            Text(
                reasonText(reason, labels).substringAfter(": ").replaceFirstChar(Char::uppercase) + ": " + apps.sorted().joinToString(),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 14.sp,
            )
        }
    }
}

private fun reasonText(r: StartReason?, labels: Map<String, String>): String = when (r) {
    null, StartReason.Unknown -> tr("В это включение: нет данных", "This boot: no data")
    StartReason.Self -> tr("В это включение: запустилось само", "This boot: started on its own")
    StartReason.User -> tr("В это включение: открыто вручную", "This boot: opened by hand")
    StartReason.Service -> tr("В это включение: запущено службой по запросу другого приложения", "This boot: started for a service another app called")
    StartReason.NotStarted -> tr("В это включение: не запускалось", "This boot: did not start")
    is StartReason.OpenedBy -> r.by?.let { tr("В это включение: открыто приложением ${labels[it] ?: it}", "This boot: opened by ${labels[it] ?: it}") }
        ?: tr("В это включение: открыто другим приложением (кем — журнал уже не помнит)", "This boot: opened by another app (the log no longer says which)")
}

@Composable
private fun Card(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surface).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        content = content,
    )
}
