package app.mcleaner.ui.maintenance

import androidx.compose.foundation.BorderStroke
import androidx.compose.material3.ButtonDefaults
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mcleaner.core.i18n.count
import app.mcleaner.core.i18n.tr
import app.mcleaner.core.maintenance.CompileProgress
import app.mcleaner.core.maintenance.Dexopt
import app.mcleaner.core.maintenance.ReserveState
import app.mcleaner.core.policy.BoostPolicy
import app.mcleaner.domain.LaunchResult
import app.mcleaner.ui.common.Formatters
import app.mcleaner.ui.common.InfoButton
import app.mcleaner.ui.common.InfoPart
import app.mcleaner.ui.common.MinTouch
import app.mcleaner.ui.common.TitleWithInfo
import app.mcleaner.ui.common.containerViewModel
import app.mcleaner.ui.theme.Palette

@Composable
fun MaintenanceScreen() {
    val vm = containerViewModel { MaintenanceViewModel(it) }
    val ui by vm.ui.collectAsStateWithLifecycle()
    val progress by vm.compile.collectAsStateWithLifecycle()
    val trim by vm.trim.collectAsStateWithLifecycle()
    val access by vm.access.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle(null)
    val full = access.ready
    val running = ui.working || progress != null
    val folded by vm.folded.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var picking by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(ui.message) {
        ui.message?.let {
            snackbar.showSnackbar(it)
            vm.consumeMessage()
        }
    }
    LaunchedEffect(full) { vm.refresh() }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Card {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.weight(1f)) {
                        TitleWithInfo(tr("Обслуживание", "Maintenance"), tr("Что делает «Обслужить сейчас»", "What «Run now» does"), maintenanceInfo())
                        Text(
                            tr(
                                "Лучше запускать на стоянке: несколько минут процессор будет загружен.",
                                "Best run while parked: the CPU is busy for a few minutes.",
                            ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        settings?.lastMaintenanceMs?.let {
                            Text(tr("Последний раз: ", "Last run: ") + Formatters.dateTime(it), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    if (running) {
                        OutlinedButton(onClick = vm::stop, enabled = ui.working && !ui.stopping && ui.rollingBack == null, modifier = Modifier.heightIn(min = MinTouch)) { Text(tr("Остановить", "Stop")) }
                    } else {
                        Button(onClick = vm::runAll, enabled = full && !ui.loading, modifier = Modifier.heightIn(min = MinTouch)) { Text(tr("Обслужить сейчас", "Run now")) }
                    }
                }
                SwitchLine(
                    tr("Раз в неделю автоматически", "Weekly, automatically"),
                    tr("Не раньше чем через 10 минут после включения магнитолы, только в полном режиме.", "Not earlier than 10 minutes after the head unit starts, full mode only."),
                    settings?.weeklyMaintenance == true,
                    vm::setWeekly,
                )
                if (!full) Text(tr("Компиляция, накопитель и «Без фона» работают в полном режиме.", "Compiling, storage and «No background» need full mode."), color = Palette.Warn)
            }

            FoldCard(
                tr("Ускорение приложений", "App compilation"),
                summary = when {
                    ui.measuring != null -> ui.measuring!!
                    progress != null -> CompileText.headline(progress!!) { ui.labels[it] ?: it }
                    !full -> tr("Нужен полный режим", "Needs full mode")
                    ui.loading && ui.plan.isEmpty() -> tr("Проверяю…", "Checking…")
                    else -> CompileText.summary(ui.plan.size, ui.ready.size)
                },
                folded = MaintenanceBlock.COMPILE in folded,
                onFold = { vm.setFolded(MaintenanceBlock.COMPILE, it) },
                info = { InfoButton(tr("Что такое компиляция", "What compiling is"), compileInfo()) },
            ) { CompileBlock(ui, progress, full, running, vm) }

            FoldCard(
                tr("Накопитель", "Storage"),
                summary = when {
                    ui.testing -> tr("Идёт тест скорости…", "Speed test is running…")
                    trim?.running == true -> tr("Идёт обслуживание (TRIM)…", "Trim is running…")
                    else -> ui.storage?.disk?.partitions?.firstOrNull { it.name == "Data" }
                        ?.let { tr("Свободно ${Formatters.bytes(it.freeBytes)} из ${Formatters.bytes(it.totalBytes)}", "${Formatters.bytes(it.freeBytes)} free of ${Formatters.bytes(it.totalBytes)}") }.orEmpty()
                },
                folded = MaintenanceBlock.STORAGE in folded,
                onFold = { vm.setFolded(MaintenanceBlock.STORAGE, it) },
                info = { InfoButton(tr("Что показывает «Накопитель»", "What «Storage» shows"), storageInfo()) },
            ) { StorageBlock(ui, trim, full, running, vm) }

            FoldCard(
                tr("Без фона", "No background"),
                summary = if (ui.noBackground.isEmpty()) tr("Список пуст", "The list is empty") else tr("В списке: ${ui.noBackground.size}", "In the list: ${ui.noBackground.size}"),
                folded = MaintenanceBlock.BACKGROUND in folded,
                onFold = { vm.setFolded(MaintenanceBlock.BACKGROUND, it) },
                info = { InfoButton(tr("Что делает «Без фона»", "What «No background» does"), backgroundInfo()) },
            ) {
                Text(
                    tr(
                        "Приложения из списка работают, только пока открыты.",
                        "The listed apps work only while they are open.",
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (ui.suggestions.isNotEmpty()) {
                    Text(tr("Чаще всего просыпаются и останавливаются «Ускорить»:", "Most often woken up and stopped by Boost:"))
                    ui.suggestions.forEach { (pkg, times) ->
                        Row(Modifier.fillMaxWidth().heightIn(min = MinTouch), verticalAlignment = Alignment.CenterVertically) {
                            Text(ui.labels[pkg] ?: pkg, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(app.mcleaner.core.i18n.count(times, "раз", "раза", "раз", "time", "times"), color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(end = 12.dp))
                            OutlinedButton(onClick = { vm.setNoBackground(pkg, true) }, enabled = full, modifier = Modifier.heightIn(min = MinTouch)) { Text(tr("Ограничить", "Restrict")) }
                        }
                    }
                }
                if (ui.noBackground.isEmpty()) Text(tr("Список пуст", "The list is empty"), color = MaterialTheme.colorScheme.onSurfaceVariant)
                ui.noBackground.forEach { e ->
                    Row(Modifier.fillMaxWidth().heightIn(min = MinTouch), verticalAlignment = Alignment.CenterVertically) {
                        Text(e.label, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            when (e.restricted) {
                                true -> tr("ограничено", "restricted")
                                false -> tr("не применено", "not applied")
                                null -> "—"
                            },
                            color = if (e.restricted == true) Palette.Good else Palette.Warn,
                            modifier = Modifier.padding(end = 12.dp),
                        )
                        TextButton(onClick = { vm.setNoBackground(e.packageName, false) }, enabled = full, modifier = Modifier.heightIn(min = MinTouch)) { Text(tr("Вернуть", "Restore")) }
                    }
                }
                OutlinedButton(onClick = { picking = true }, enabled = full, modifier = Modifier.heightIn(min = MinTouch)) { Text(tr("+ Добавить", "+ Add")) }
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }

    if (picking) {
        AlertDialog(
            onDismissRequest = { picking = false },
            confirmButton = { TextButton(onClick = { picking = false }, modifier = Modifier.heightIn(min = MinTouch)) { Text(tr("Закрыть", "Close")) } },
            title = { Text(tr("Ограничить фоновую работу", "Restrict background work")) },
            text = {
                if (ui.candidates.isEmpty()) {
                    Text(
                        tr(
                            "Подходящих приложений нет: системные, приложения машины, белый список, лаунчер, клавиатура и службы кнопок руля ограничивать нельзя.",
                            "No suitable apps: system and car apps, the whitelist, launcher, keyboard and steering-button services cannot be restricted.",
                        ),
                    )
                }
                LazyColumn(Modifier.heightIn(max = 420.dp)) {
                    items(ui.candidates, key = { it.packageName }) { a ->
                        Column(
                            Modifier.fillMaxWidth().heightIn(min = MinTouch).clickable {
                                vm.setNoBackground(a.packageName, true)
                                picking = false
                            }.padding(vertical = 6.dp),
                        ) {
                            Text(a.label)
                            Text(a.packageName, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
                        }
                    }
                }
            },
        )
    }
}

@Composable
private fun CompileBlock(ui: MaintenanceUi, progress: CompileProgress?, full: Boolean, running: Boolean, vm: MaintenanceViewModel) {
    // The run takes the place of the list, so it is seen from the button that started it.
    val steps = progress?.steps?.ifEmpty { null } ?: ui.runSteps
    val active = steps.isNotEmpty()
    val runView = remember { BringIntoViewRequester() }
    val resultView = remember { BringIntoViewRequester() }
    var ran by remember { mutableStateOf(false) }
    val headPx = with(LocalDensity.current) { 160.dp.toPx() }
    LaunchedEffect(active) {
        if (active && ui.runSteps.isNotEmpty()) {
            ran = true
            runView.showFromTop(headPx)
        }
    }
    // After the refresh: the compiled apps leave the list above the result and move it.
    LaunchedEffect(active, ui.loading) {
        if (!active && !ui.loading && ran) {
            // First: a drag during the scroll cancels it, and it must not come back at a later refresh.
            ran = false
            if (ui.lastCompile != null) resultView.showFromTop(headPx)
        }
    }
    if (active) {
        CompileRunView(ui, steps, progress, vm::icon, vm::stop, Modifier.bringIntoViewRequester(runView))
        return
    }
    Text(
        if (ui.loading && ui.plan.isEmpty()) tr("Проверяю…", "Checking…")
        else tr(
            "Подготовлено хорошо: ${ui.ready.size} из ${ui.total}. Скомпилировать стоит: ${count(ui.plan.size, "приложение", "приложения", "приложений", "app", "apps")}, выбрано ${ui.selected.size}.",
            "Well prepared: ${ui.ready.size} of ${ui.total}. Worth compiling: ${ui.plan.size} apps, ${ui.selected.size} selected.",
        ),
    )
    Text(
        tr(
            "Приложения будут быстрее открываться и меньше подтормаживать. Память и фоновую нагрузку это не меняет.",
            "Apps open faster and stutter less. Memory and background load do not change.",
        ),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (ui.plan.isNotEmpty()) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { vm.selectAll(true) }, enabled = !running, modifier = Modifier.heightIn(min = MinTouch)) { Text(tr("Выбрать все", "Select all")) }
            TextButton(onClick = { vm.selectAll(false) }, enabled = !running, modifier = Modifier.heightIn(min = MinTouch)) { Text(tr("Снять все", "Select none")) }
        }
    }
    ui.plan.forEach { step ->
        Row(
            Modifier.fillMaxWidth().heightIn(min = MinTouch).clickable(enabled = !running) { vm.toggle(step.packageName) },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            androidx.compose.material3.Checkbox(checked = step.packageName in ui.selected, onCheckedChange = { vm.toggle(step.packageName) }, enabled = !running)
            Text(ui.labels[step.packageName] ?: step.packageName, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                CompileText.status(ui.statuses[step.packageName]) + " → " + if (step.mode == Dexopt.FULL) tr("полностью", "fully") else tr("по профилю", "by profile"),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    if (ui.plan.isNotEmpty()) {
        MeasureSwitch(ui, enabled = !running, vm::setMeasureLaunch)
        CompileButton(tr("Скомпилировать мои: ${ui.selected.size}", "Compile mine: ${ui.selected.size}"), full && !running && ui.selected.isNotEmpty(), vm::compileOnly)
    }
    if (ui.refused.isNotEmpty()) {
        Text(tr("Android не компилирует — пропускаю до обновления приложения:", "Android refuses to compile these — skipped until the app updates:"), color = MaterialTheme.colorScheme.onSurfaceVariant)
        ui.refused.forEach { pkg ->
            Row(Modifier.fillMaxWidth().heightIn(min = MinTouch), verticalAlignment = Alignment.CenterVertically) {
                Text(ui.labels[pkg] ?: pkg, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                TextButton(onClick = { vm.retryRefused(pkg) }, enabled = full && !running, modifier = Modifier.heightIn(min = MinTouch)) { Text(tr("Попробовать снова", "Try again")) }
            }
        }
    }
    if (ui.ready.isNotEmpty()) ReadyApps(ui, canRollBack = full && !running, { vm.rollBack(it) })
    if (ui.system.isNotEmpty()) SystemApps(ui, enabled = full && !running, vm::toggleSystem, vm::setMeasureLaunch, vm::compileSystem)
    if (ui.rolledBack.isNotEmpty()) {
        Text(
            tr("Вы откатили — не компилирую ни вручную, ни раз в неделю:", "Rolled back by you — not compiled by hand or weekly:"),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        ui.rolledBack.forEach { pkg ->
            Row(Modifier.fillMaxWidth().heightIn(min = MinTouch), verticalAlignment = Alignment.CenterVertically) {
                Text(ui.labels[pkg] ?: pkg, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(CompileText.status(ui.statuses[pkg]), color = MaterialTheme.colorScheme.onSurfaceVariant)
                TextButton(onClick = { vm.forgetRollback(pkg) }, enabled = !running, modifier = Modifier.heightIn(min = MinTouch)) { Text(tr("Вернуть в список", "Return to the list")) }
            }
        }
    }
    ui.lastCompile?.let { r ->
        Column(Modifier.bringIntoViewRequester(resultView), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            androidx.compose.material3.HorizontalDivider()
            Text(tr("Результат", "Result"), style = MaterialTheme.typography.titleSmall)
            Line(tr("Скомпилировано", "Compiled"), tr("${r.outcomes.count { it.ok }} из ${r.outcomes.size}", "${r.outcomes.count { it.ok }} of ${r.outcomes.size}"))
            Line(tr("Заняло места", "Space used"), Formatters.bytes(r.spaceUsedBytes))
            Line(tr("Время", "Time"), tr("${r.durationMs / 1000} с", "${r.durationMs / 1000} s"))
            r.outcomes.forEach { o ->
                Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                    Text(ui.labels[o.packageName] ?: o.packageName, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(CompileText.outcome(o.before, o.after, o.ok, o.refused), color = if (o.ok) MaterialTheme.colorScheme.onSurfaceVariant else Palette.Warn)
                    ui.launch[o.packageName]?.let { l -> Text(launchText(l), color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
            }
        }
    }
}

/** Folded, nothing ticked: a system app is compiled only when the user picks it. */
@Composable
private fun SystemApps(ui: MaintenanceUi, enabled: Boolean, onToggle: (String) -> Unit, onMeasure: (Boolean) -> Unit, onCompile: () -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().heightIn(min = MinTouch).clickable { expanded = !expanded },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(tr("Системные приложения: можно ускорить ${ui.system.size} из ${ui.systemTotal}", "System apps: ${ui.system.size} of ${ui.systemTotal} can be sped up"), Modifier.weight(1f))
        Text(if (expanded) tr("Скрыть", "Hide") else tr("Показать", "Show"), color = MaterialTheme.colorScheme.primary)
    }
    if (!expanded) return
    Text(
        tr(
            "Пришли с прошивкой и скомпилированы не полностью, их тоже можно ускорить. Начните с одного-двух, которыми пользуетесь чаще всего. Если станет хуже, нажмите «Откатить» в «Уже подготовлены». Раз в неделю они не компилируются, после обновления прошивки отметьте их снова.",
            "Came with the firmware and are not fully compiled; they can be sped up too. Start with one or two you use most. If an app gets worse, press «Roll back» under «Already prepared». They are not compiled weekly; tick them again after a firmware update.",
        ),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    ui.system.forEach { step ->
        val pkg = step.packageName
        Row(
            Modifier.fillMaxWidth().heightIn(min = MinTouch).clickable(enabled = enabled) { onToggle(pkg) },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            androidx.compose.material3.Checkbox(checked = pkg in ui.systemSelected, onCheckedChange = { onToggle(pkg) }, enabled = enabled)
            Text(
                (ui.labels[pkg] ?: pkg) + if (BoostPolicy.isCarSystem(pkg)) tr(" · приложение машины", " · car app") else "",
                Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(CompileText.status(ui.statuses[pkg]) + " → " + CompileText.status(step.mode), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    MeasureSwitch(ui, enabled, onMeasure)
    CompileButton(tr("Скомпилировать системные: ${ui.systemSelected.size}", "Compile system: ${ui.systemSelected.size}"), enabled && ui.systemSelected.isNotEmpty(), onCompile)
}

/** One setting for both lists. */
@Composable
private fun MeasureSwitch(ui: MaintenanceUi, enabled: Boolean, onChange: (Boolean) -> Unit) = SwitchLine(
    tr("Замерить запуск до и после", "Measure start-up before and after"),
    tr(
        "Каждое выбранное приложение откроется на экране по 4 раза до и после компиляции и закроется — одна-две минуты на приложение. Работающие сейчас и приложения машины не замеряются. Только на стоянке.",
        "Each selected app opens on screen 4 times before and after compiling and is closed again — one or two minutes per app. Apps running now and car apps are not measured. Parked only.",
    ),
    ui.measureLaunch,
    { if (enabled) onChange(it) },
)

/** Green while there is something to compile. */
@Composable
private fun CompileButton(text: String, enabled: Boolean, onClick: () -> Unit) = OutlinedButton(
    onClick = onClick,
    enabled = enabled,
    modifier = Modifier.heightIn(min = MinTouch),
    colors = ButtonDefaults.outlinedButtonColors(
        containerColor = Palette.Good.copy(alpha = 0.18f),
        contentColor = MaterialTheme.colorScheme.onSurface,
    ),
    border = if (enabled) BorderStroke(1.5.dp, Palette.Good) else ButtonDefaults.outlinedButtonBorder(enabled = false),
) {
    Text(text)
}

/** The whole block if it fits, else its top [headPx]: a block taller than the screen would show its end. */
private suspend fun BringIntoViewRequester.showFromTop(headPx: Float) {
    withFrameNanos { } // laid out by then
    bringIntoView()
    bringIntoView(Rect(0f, 0f, 1f, headPx))
}

/** Folded by default: answers «why is my navigator not in the list». */
@Composable
private fun ReadyApps(ui: MaintenanceUi, canRollBack: Boolean, onRollBack: (String) -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().heightIn(min = MinTouch).clickable { expanded = !expanded },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(tr("Уже подготовлены: ${ui.ready.size}", "Already prepared: ${ui.ready.size}"), Modifier.weight(1f))
        Text(if (expanded) tr("Скрыть", "Hide") else tr("Показать", "Show"), color = MaterialTheme.colorScheme.primary)
    }
    if (!expanded) return
    Text(
        tr(
            "Компилировать их снова не нужно. После обновления приложение обычно возвращается в список. «Откатить» возвращает состояние, которое было до компиляции (не скомпилированное станет облегчённым), и освобождает место — например, если после компиляции приложение работает хуже. «С прошивки» — так его подготовил изготовитель. Если прежнее состояние неизвестно (компилировала старая версия MCleaner или сам Android), своё приложение вернётся в облегчённое, а у системного кнопки нет.",
            "No need to compile these again. After an update an app usually returns to the list. «Roll back» returns the state before compiling (an app that was not compiled becomes light) and frees the space — for example, if an app works worse after compiling. «From the firmware» — prepared so by the manufacturer. If the earlier state is not known (compiled by an older MCleaner or by Android itself), your app goes back to light, and a system app has no button.",
        ),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    ui.ready.forEach { pkg ->
        Row(Modifier.fillMaxWidth().heightIn(min = MinTouch), verticalAlignment = Alignment.CenterVertically) {
            Text(ui.labels[pkg] ?: pkg, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                CompileText.status(ui.statuses[pkg]) + if (pkg in ui.prebuilt) tr(", с прошивки", ", from the firmware") else "",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            ui.rollBackTo[pkg]?.let { mode ->
                TextButton(onClick = { onRollBack(pkg) }, enabled = canRollBack, modifier = Modifier.heightIn(min = MinTouch)) {
                    Text(if (ui.rollingBack == pkg) tr("Откатываю…", "Rolling back…") else tr("Откатить → ", "Roll back → ") + CompileText.status(mode))
                }
            }
        }
    }
}

private fun launchText(l: LaunchCompare): String {
    val skipped = (l.before as? LaunchResult.Skipped) ?: (l.after as? LaunchResult.Skipped)
    if (skipped != null) return tr("запуск не замерен: ", "start-up not measured: ") + skipped.reason
    return CompileText.launch((l.before as? LaunchResult.Measured)?.ms, (l.after as? LaunchResult.Measured)?.ms)
}

private fun maintenanceInfo() = listOf(
    InfoPart(
        null,
        tr(
            "Компилирует отмеченные ниже приложения (кроме списка «Системные приложения», у него своя кнопка), затем просит накопитель убрать удалённые данные (TRIM), если прошивка это умеет.",
            "Compiles the apps ticked below (except the «System apps» list, which has its own button), then asks the storage to clean up deleted data (TRIM) if the firmware supports it.",
        ),
    ),
    InfoPart(
        tr("Зачем вручную", "Why by hand"),
        tr(
            "Android компилирует приложения сам, но только когда устройство простаивает на зарядке. Магнитола так почти не бывает, поэтому сама она компиляцию обычно не проходит.",
            "Android compiles apps on its own, but only when the device sits idle and charging. A head unit almost never does, so it usually never gets compiled.",
        ),
    ),
)

private fun storageInfo() = listOf(
    InfoPart(
        tr("Что здесь", "What is here"),
        tr(
            "Свободное место, скорость и износ встроенной памяти магнитолы, а также приложения, которые больше всех на неё пишут. Чем меньше лишней записи, тем дольше она прослужит. Если прошивка не отдаёт какие-то данные, этих строк нет.",
            "Free space, speed and wear of the unit's built-in storage, and the apps that write to it most. Less needless writing means a longer life. Lines the firmware gives no data for are not shown.",
        ),
    ),
    InfoPart(
        tr("Обслуживание накопителя (TRIM)", "Storage trim (TRIM)"),
        tr(
            "Сообщает накопителю, какие блоки свободны, чтобы запись со временем не замедлялась. Ваши файлы не меняются. Не все магнитолы это поддерживают: если ваша не умеет, раздел скрывается.",
            "Tells the storage which blocks are free, so writes do not slow down over time. Your files do not change. Not every head unit supports it: if yours does not, the section is hidden.",
        ),
    ),
    InfoPart(
        tr("Тест скорости", "Speed test"),
        tr(
            "Запись: 256 МБ в папку MCleaner, затем удаляются. Чтение: самый крупный APK приложения, которое сейчас не запущено, — его, скорее всего, нет в памяти, поэтому замер честнее. Часто запускать не стоит: каждый тест — лишняя запись.",
            "Write: 256 MB into MCleaner's folder, then deleted. Read: the largest APK of an app that is not running — it is most likely not in memory, so the number is fairer. Do not run it often: every test is extra writing.",
        ),
    ),
)

private fun backgroundInfo() = listOf(
    InfoPart(
        tr("Что это", "What it is"),
        tr(
            "Приложение работает, пока открыто. В фоне его службы, задачи и будильники не запускаются — то же «Ограничение фоновой работы», что в настройках Android.",
            "The app works while it is open. In the background its services, jobs and alarms do not start — the same «background restriction» as in Android settings.",
        ),
    ),
    InfoPart(
        tr("Кому подходит", "What it suits"),
        tr(
            "Приложениям, которые сами просыпаются и занимают память, хотя нужны изредка. Не добавляйте то, что должно работать в фоне: от него перестанут приходить уведомления и фоновые обновления.",
            "Apps that wake up on their own and take memory though you need them rarely. Do not add what must work in the background: its notifications and background updates stop.",
        ),
    ),
    InfoPart(
        tr("Как отменить", "How to undo"),
        tr(
            "Кнопкой «Вернуть» рядом с приложением. Системные приложения, приложения машины, белый список, лаунчер, клавиатуру и службы кнопок руля ограничить нельзя.",
            "With «Restore» next to the app. System and car apps, the whitelist, launcher, keyboard and steering-button services cannot be restricted.",
        ),
    ),
)

private fun compileInfo() = listOf(
    InfoPart(
        tr("Что это", "What it is"),
        tr(
            "Приложение хранится в виде промежуточного кода. Пока оно не скомпилировано, Android переводит этот код в команды процессора прямо во время работы — при каждом запуске заново. Компиляция делает это один раз заранее и сохраняет результат на накопитель.",
            "An app is stored as intermediate code. Until it is compiled, Android translates that code into CPU instructions while the app runs — again on every start. Compiling does it once in advance and saves the result to storage.",
        ),
    ),
    InfoPart(
        tr("Что даёт", "What you get"),
        tr(
            "Быстрее холодный запуск (когда приложение открывается с нуля), плавнее прокрутка и первые минуты работы, чуть меньше нагрузка на процессор, пока приложение открыто. Свободной памяти больше не станет, фоновая нагрузка не изменится.",
            "Faster cold start (when the app opens from scratch), smoother scrolling and first minutes of use, slightly less CPU while the app is open. Free memory does not grow and background load does not change.",
        ),
    ),
    InfoPart(
        tr("Насколько", "How much"),
        tr(
            "Зависит от того, что было. «Не скомпилировано» или «облегчённо» → «полностью»: запуск быстрее, ориентир — до 30 %, у тяжёлых приложений (навигатор) заметнее всего. До «по профилю» — тоже быстрее, но чуть меньше. «По профилю» → «полностью»: выигрыш небольшой — по профилю уже скомпилировано всё, чем вы пользуетесь.",
            "Depends on the starting point. «Not compiled» or «light» → «fully»: start-up is faster, roughly up to 30 %, most noticeable for heavy apps (navigator). To «by profile» — also faster, a bit less. «By profile» → «fully»: a small gain — the profile already covers what you use.",
        ),
    ),
    InfoPart(
        tr("Состояния", "States"),
        tr(
            "Полностью — скомпилировано всё приложение. По профилю — только то, чем вы пользуетесь (так делает сам Android). Облегчённо — только проверено и чуть ускорено. Не скомпилировано — всё переводится на ходу.",
            "Fully — the whole app is compiled. By profile — only the parts you use (what Android does itself). Light — only verified and slightly sped up. Not compiled — everything is translated on the fly.",
        ),
    ),
    InfoPart(
        tr("Что выбрано и цена", "What is chosen and the cost"),
        tr(
            "Белый список и лаунчер — полностью: ими вы пользуетесь чаще всего. Остальные свои — по профилю: компилируется только то, чем вы пользуетесь, поэтому места уходит меньше. Сколько даёт компиляция на вашей магнитоле, покажет «Замерить запуск». Системные из отдельного списка — полностью, раз вы отметили их сами. Цена: десятки МБ на накопителе на приложение и несколько минут работы процессора. После обновления приложения Android сбрасывает его до «облегчённо» — поэтому есть запуск раз в неделю. Снимите галочку, чтобы пропустить приложение. Службы прошивки без значка не предлагаются и в счёт не идут.",
            "Whitelist and launcher fully: you use them most. Your other apps by profile: only the parts you use are compiled, so they take less space. «Measure start-up» shows what compiling gives on your unit. System apps from the separate list fully, since you ticked them yourself. Cost: tens of MB of storage per app and a few minutes of CPU. An app update resets it to «light» — hence the weekly run. Untick an app to skip it. Firmware services without an icon are not offered or counted.",
        ),
    ),
)


@Composable
private fun StorageBlock(ui: MaintenanceUi, trim: app.mcleaner.domain.TrimProgress?, full: Boolean, running: Boolean, vm: MaintenanceViewModel) {
    val s = ui.storage
    s?.disk?.partitions?.forEach { p ->
        val name = when (p.name) {
            "Data" -> tr("Данные и приложения", "Data and apps")
            "System" -> tr("Система", "System")
            else -> p.name
        }
        Line(name, tr("свободно ${Formatters.bytes(p.freeBytes)} из ${Formatters.bytes(p.totalBytes)}", "${Formatters.bytes(p.freeBytes)} free of ${Formatters.bytes(p.totalBytes)}"))
    }
    s?.disk?.writeLatencyMs?.let { Line(tr("Задержка записи (замер системы)", "Write latency (system test)"), tr("$it мс", "$it ms")) }
    s?.disk?.recentWriteKbps?.let { Line(tr("Недавняя скорость записи (замер системы)", "Recent write speed (system)"), tr("${it / 1024} МБ/с", "${it / 1024} MB/s")) }
    s?.let { Line(tr("Работает с включения", "Up since start"), hours(it.uptimeMs)) }
    s?.life?.let { Line(tr("Износ (оценка контроллера)", "Wear (controller estimate)"), "${it.usedFromPercent}–${it.usedToPercent}%") }
    s?.reserve?.let {
        Line(
            tr("Резерв блоков", "Spare blocks"),
            when (it) {
                ReserveState.NORMAL -> tr("в норме", "normal")
                ReserveState.WARNING -> tr("израсходован на 80% — пора думать о замене", "80% used — consider replacement")
                ReserveState.URGENT -> tr("почти исчерпан", "almost exhausted")
            },
        )
    }
    if (full && s != null && s.life == null && s.reserve == null) {
        Text(
            tr(
                "Износ контроллер не отдаёт: файлы eMMC и UFS на этой прошивке закрыты (проверенные пути записаны в журнал).",
                "The controller does not expose wear: eMMC and UFS files are closed on this firmware (checked paths are in the journal).",
            ),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    // Who writes the most: wear comes from writes, and this is available on Android 9 through storaged.
    if (s != null && s.topWriters.isNotEmpty()) {
        androidx.compose.material3.HorizontalDivider()
        Text(tr("Кто больше всех пишет на накопитель", "Biggest writers to storage"), style = MaterialTheme.typography.titleSmall)
        s.totalWrittenBytes?.let {
            Text(tr("Всего записано приложениями за период, который хранит система (около суток): ${Formatters.bytes(it)}", "Written by apps over the period the system keeps (about a day): ${Formatters.bytes(it)}"), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        s.topWriters.forEach { w ->
            Line(ui.labels[w.packageName] ?: w.packageName, tr("записано ${Formatters.bytes(w.writtenBytes)}, прочитано ${Formatters.bytes(w.readBytes)}", "written ${Formatters.bytes(w.writtenBytes)}, read ${Formatters.bytes(w.readBytes)}"))
        }
    }

    ui.storage?.systemMaintenance?.let { Line(tr("Обслуживание самим Android", "Android's own maintenance"), Formatters.systemDate(it)) }
    // Trim: what was before, progress, result. Gone on a unit whose storage refused it (until a firmware update).
    val unsupported by vm.trimUnsupported.collectAsStateWithLifecycle()
    if (!unsupported || trim?.running == true) {
        androidx.compose.material3.HorizontalDivider()
        Text(tr("Обслуживание накопителя (TRIM)", "Storage trim (TRIM)"), style = MaterialTheme.typography.titleSmall)
        TrimSection(s, trim, full, running, vm)
    }

    // Speed tests.
    androidx.compose.material3.HorizontalDivider()
    Text(tr("Скорость", "Speed"), style = MaterialTheme.typography.titleSmall)
    val last = ui.speed.firstOrNull()
    if (ui.testing) {
        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        Text(tr("Тестирую: пишу 256 МБ, затем читаю крупный файл…", "Testing: writing 256 MB, then reading a large file…"))
    } else if (last != null) {
        Row(horizontalArrangement = Arrangement.spacedBy(32.dp)) {
            Column {
                Text(tr("Запись", "Write"), color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(tr("${mbps(last.writeMBps)} МБ/с", "${mbps(last.writeMBps)} MB/s"), style = MaterialTheme.typography.headlineSmall)
            }
            Column {
                Text(tr("Чтение", "Read"), color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(last.readMBps?.let { tr("${mbps(it)} МБ/с", "${mbps(it)} MB/s") } ?: "—", style = MaterialTheme.typography.headlineSmall)
            }
            Column {
                Text(tr("Когда", "When"), color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(Formatters.dateTime(last.timeMs), style = MaterialTheme.typography.titleMedium)
            }
        }
        if ((last.readMBps ?: 0.0) > app.mcleaner.domain.Maintenance.CACHED_READ_MBPS) {
            Text(tr("Чтение подозрительно быстрое — файл, видимо, был в памяти, цифра завышена.", "Read is suspiciously fast — the file was probably in memory; the number is too high."), color = Palette.Warn)
        }
        if (ui.speed.size > 1) {
            Text(tr("Предыдущие замеры (запись / чтение):", "Earlier tests (write / read):"), color = MaterialTheme.colorScheme.onSurfaceVariant)
            ui.speed.drop(1).take(5).forEach { p ->
                Line(Formatters.dateTime(p.timeMs), "${mbps(p.writeMBps)} / ${p.readMBps?.let(::mbps) ?: "—"}" + tr(" МБ/с", " MB/s"))
            }
        }
    } else {
        Text(tr("Ещё не тестировали.", "Not tested yet."), color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    OutlinedButton(onClick = vm::speedTest, enabled = !ui.testing, modifier = Modifier.heightIn(min = MinTouch)) { Text(tr("Тест скорости", "Speed test")) }
}

@Composable
private fun TrimSection(s: app.mcleaner.domain.StorageInfo?, trim: app.mcleaner.domain.TrimProgress?, full: Boolean, running: Boolean, vm: MaintenanceViewModel) {
    val before = s?.trimsSinceBoot.orEmpty().filter { it !is app.mcleaner.core.maintenance.TrimEvent.Started }
    Line(
        tr("До запуска", "Before"),
        when {
            app.mcleaner.core.maintenance.VoldTrimLog.noneSupported(before) -> tr("накопитель не поддерживает TRIM", "storage does not support TRIM")
            before.isNotEmpty() -> tr("с включения: ", "since start: ") + trimText(before.last())
            else -> tr("с включения не выполнялось", "not run since start")
        },
    )
    trim?.let { t ->
        if (t.running) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            Text(tr("Идёт обслуживание… Система сообщает:", "Trim in progress… The system reports:"))
        } else {
            Text(tr("Результат", "Result"), style = MaterialTheme.typography.titleSmall)
        }
        if (t.events.isEmpty() && !t.running) {
            Text(tr("Система ничего не сообщила о результате.", "The system reported no result."), color = Palette.Warn)
        }
        if (!t.running && app.mcleaner.core.maintenance.VoldTrimLog.noneSupported(t.events)) {
            // The car: every partition refuses TRIM. One plain line instead of six alarming ones.
            Text(
                tr(
                    "Накопитель этой магнитолы не поддерживает TRIM ни на одном разделе — обслуживать нечего, это не ошибка.",
                    "This head unit's storage does not support TRIM on any partition — nothing to maintain, not an error.",
                ),
            )
        } else {
            t.events.forEach { e -> Text("• " + trimText(e), color = if (e is app.mcleaner.core.maintenance.TrimEvent.Failed && !app.mcleaner.core.maintenance.VoldTrimLog.unsupported(e)) Palette.Warn else MaterialTheme.colorScheme.onSurface) }
        }
        if (t.timedOut) Text(tr("Ждали 3 минуты: система ещё не закончила, итог появится в журнале.", "Waited 3 minutes: the system has not finished; the result will be in the journal."), color = Palette.Warn)
    }
    OutlinedButton(onClick = vm::trim, enabled = full && !running && trim?.running != true, modifier = Modifier.heightIn(min = MinTouch)) { Text(tr("Обслужить накопитель", "Trim storage")) }

}

private fun trimText(e: app.mcleaner.core.maintenance.TrimEvent): String = when (e) {
    is app.mcleaner.core.maintenance.TrimEvent.Started -> tr("начато: ${e.path}", "started: ${e.path}")
    is app.mcleaner.core.maintenance.TrimEvent.Trimmed -> tr(
        "${e.path}: освобождено для записи ${Formatters.bytes(e.bytes)} за ${mbps(e.ms / 100 / 10.0)} с",
        "${e.path}: ${Formatters.bytes(e.bytes)} freed for writing in ${mbps(e.ms / 100 / 10.0)} s",
    )
    is app.mcleaner.core.maintenance.TrimEvent.Failed ->
        if (app.mcleaner.core.maintenance.VoldTrimLog.unsupported(e)) {
            tr("${e.path}: накопитель не поддерживает TRIM — обслуживать нечего, это не ошибка", "${e.path}: the storage does not support TRIM — nothing to do, not an error")
        } else {
            tr("${e.path}: не выполнено — ${e.reason}", "${e.path}: failed — ${e.reason}")
        }
}

internal fun mbps(v: Double): String = tr(v.toString().replace('.', ','), v.toString())

private fun hours(ms: Long): String {
    val h = ms / 3_600_000
    val m = ms / 60_000 % 60
    return tr("$h ч $m мин", "$h h $m min")
}

@Composable
private fun Line(label: String, value: String, color: androidx.compose.ui.graphics.Color? = null) {
    Row(Modifier.fillMaxWidth()) {
        Text(label, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(value, color = color ?: MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun FoldCard(
    title: String,
    summary: String,
    folded: Boolean,
    onFold: (Boolean) -> Unit,
    info: @Composable () -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) = Card {
    Row(
        Modifier.fillMaxWidth().heightIn(min = MinTouch).clip(RoundedCornerShape(8.dp)).clickable { onFold(!folded) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        info()
        Text(
            if (folded) summary else "",
            Modifier.weight(1f).padding(horizontal = 12.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.End,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Icon(
            if (folded) Icons.Outlined.ExpandMore else Icons.Outlined.ExpandLess,
            contentDescription = if (folded) tr("Развернуть", "Expand") else tr("Свернуть", "Collapse"),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (!folded) content()
}

@Composable
private fun SwitchLine(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = MinTouch), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title)
            Text(subtitle, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun Card(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surface).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        content = content,
    )
}
