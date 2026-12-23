package app.mcleaner.ui.settings

import app.mcleaner.core.access.RootState
import app.mcleaner.core.i18n.tr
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mcleaner.privileged.ShizukuState
import app.mcleaner.ui.common.Badge
import app.mcleaner.ui.common.BadgeKind
import app.mcleaner.ui.cleanup.AutoCleanRows
import app.mcleaner.ui.common.FoldCard
import app.mcleaner.ui.common.FoldPlate
import app.mcleaner.ui.common.MinTouch
import app.mcleaner.ui.common.Plate
import app.mcleaner.ui.common.Summary
import app.mcleaner.ui.common.containerViewModel
import app.mcleaner.ui.common.title
import app.mcleaner.ui.common.container

@Composable
fun SettingsScreen() {
    val vm = containerViewModel { SettingsViewModel(it) }
    val settings by vm.settings.collectAsStateWithLifecycle()
    val access by vm.access.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val whitelist by vm.whitelistEntries.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val full = access.ready

    LaunchedEffect(Unit) { vm.refreshAccess() }
    val unfrozen by vm.unfrozen.collectAsStateWithLifecycle()
    val unfreezing by vm.unfreezing.collectAsStateWithLifecycle()
    LaunchedEffect(unfrozen) {
        val (pkg, label) = unfrozen ?: return@LaunchedEffect
        val r = snackbar.showSnackbar(tr("$label разморожено", "$label unfrozen"), actionLabel = tr("Открыть", "Open"), duration = androidx.compose.material3.SnackbarDuration.Long)
        if (r == androidx.compose.material3.SnackbarResult.ActionPerformed) vm.openApp(pkg, label)
        vm.consumeUnfrozen()
    }
    LaunchedEffect(message) {
        message?.let {
            snackbar.showSnackbar(it)
            vm.consumeMessage()
        }
    }

    val folded by vm.folds.folded.collectAsStateWithLifecycle()

    @Composable
    fun Block(block: SettingsBlock, title: String, summary: Summary, content: @Composable ColumnScope.() -> Unit) =
        FoldCard(title, summary, block in folded, { vm.folds.set(block, it) }, content = content)

    @Composable
    fun SubBlock(block: SettingsBlock, title: String, summary: Summary, content: @Composable ColumnScope.() -> Unit) =
        FoldPlate(title, summary, block in folded, { vm.folds.set(block, it) }, content)

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Block(SettingsBlock.ACCESS, tr("Полный режим", "Full mode"), SettingsText.access(access)) {
                if (access.root != RootState.NO_SU || settings?.rootEnabled == true) Plate { RootSection(vm, access, settings?.rootEnabled == true, settings?.shizukuAutostart == true, settings?.removeShizuku == true) }
                if (access.offerShizuku) Plate {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(tr("Через Shizuku", "Through Shizuku"), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                        Badge(access.shizuku.title(), if (access.shizuku == ShizukuState.READY) BadgeKind.GOOD else BadgeKind.WARN)
                    }
                    ShizukuInstallRow(container().shizukuInstaller, showButton = access.shizuku == ShizukuState.NOT_INSTALLED)
                    if (access.shizuku != ShizukuState.NOT_INSTALLED) ShizukuAutostartRows(vm, settings?.shizukuAutostart == true, full)
                    if (!full) {
                        ShizukuGuide()
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Button(
                                onClick = vm::requestPermission,
                                enabled = access.shizuku == ShizukuState.NO_PERMISSION,
                                modifier = Modifier.heightIn(min = MinTouch),
                            ) { Text(tr("Запросить разрешение", "Request permission")) }
                            OutlinedButton(onClick = vm::refreshAccess, modifier = Modifier.heightIn(min = MinTouch)) { Text(tr("Проверить снова", "Check again")) }
                        }
                    } else {
                        Text(tr("Приложения останавливаются и кэш чистится от имени системы (ADB).", "Apps are stopped and cache is cleared with system privileges (ADB)."), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            val perms = rememberPermissions(container(), full)
            Block(SettingsBlock.PERMISSIONS, tr("Разрешения", "Permissions"), SettingsText.permissions(perms.missing)) { PermissionsSection(container(), full, perms) }
            val prefs = container().ui
            val theme by prefs.theme.collectAsStateWithLifecycle()
            Block(SettingsBlock.APPEARANCE, tr("Внешний вид", "Appearance"), SettingsText.appearance(theme, prefs.language)) { AppearanceSection(prefs) }
            settings?.let { s ->
                Block(SettingsBlock.AUTOMATION, tr("Автоматика", "Automation"), SettingsText.automation(s, full, vm.missedStart)) {
                    SubBlock(SettingsBlock.BACKGROUND, tr("Работа в фоне", "Background work"), SettingsText.background(s, vm.missedStart)) {
                        SwitchRow(
                            title = tr("Работать в фоне и запускаться с магнитолой", "Run in the background and start with the head unit"),
                            subtitle = tr(
                                "MCleaner стартует после включения магнитолы и остаётся в памяти (значок в шторке): так работают автоускорение, предупреждение о памяти и автозапуск Shizuku после сна. В шторке есть кнопка «Ускорить».",
                                "MCleaner starts when the head unit turns on and stays in memory (icon in the notification shade): this keeps auto-boost, the memory warning and Shizuku autostart after sleep working. The notification has a Boost button.",
                            ),
                            checked = s.keepRunning,
                            onChange = vm::setKeepRunning,
                        )
                        if (s.keepRunning && vm.missedStart) {
                            Text(
                                tr(
                                    "В это включение магнитола не прислала MCleaner ни одного сигнала о старте (загрузка, подключение телефона по Bluetooth, установка времени), поэтому он запустился, только когда вы его открыли. Если так каждый раз — прошивка не даёт сторонним приложениям стартовать сами. Обходной путь: автозапуск MCleaner из другого приложения, например из MConfig+, если в нём есть такая функция.",
                                    "This time the head unit sent MCleaner no start signal (boot, phone over Bluetooth, clock set), so it started only when you opened it. If this happens every time, the firmware does not let third-party apps start on their own. Workaround: start MCleaner from another app's autostart, e.g. MConfig+, if it has one.",
                                ),
                                color = app.mcleaner.ui.theme.Palette.Warn,
                            )
                        }
                    }
                    SubBlock(SettingsBlock.BOOST, tr("Автоускорение", "Auto-boost"), SettingsText.boost(s, full)) {
                        SwitchRow(
                            title = tr("Автоускорение", "Auto-boost"),
                            subtitle = tr("После загрузки (через 90 с) и пробуждения магнитолы (через 30 с), не чаще раза в 10 минут. Работает только в полном режиме.", "After boot (in 90 s) and head unit wake-up (in 30 s), at most once every 10 minutes. Works only in the full mode."),
                            checked = s.autoBoost,
                            onChange = vm::setAutoBoost,
                        )
                        SwitchRow(
                            title = tr("Мягкое ускорение", "Gentle boost"),
                            subtitle = tr(
                                "Приложения, которые «Ускорить» не останавливает (навигатор, музыка, лаунчер, белый список), получают просьбу освободить память. Они продолжают работать, маршрут и музыка не прерываются.",
                                "Apps that Boost does not stop (navigator, music, launcher, whitelist) are asked to free memory. They keep running; route and music are not interrupted.",
                            ),
                            checked = s.gentleTrim,
                            onChange = vm::setGentleTrim,
                        )
                        SwitchRow(
                            title = tr("Останавливать Google-сервисы", "Stop Google services"),
                            subtitle = tr("Освобождает больше памяти, но Google-сервисы сразу перезапускаются, а Play и зависящие от него приложения могут сбоить.", "Frees more memory, but Google services restart right away, and Play and apps that depend on it may misbehave."),
                            checked = s.stopGoogle,
                            onChange = vm::setStopGoogle,
                        )
                        AutomationRows(s, full, vm)
                    }
                    SubBlock(SettingsBlock.CLEAN, tr("Автоочистка", "Automatic cleanup"), SettingsText.clean(s, full)) {
                        AutoCleanRows(s, full, vm::setAutoClean, vm::setAutoCleanSystemLogs)
                    }
                }
            }
            Block(SettingsBlock.WHITELIST, tr("Белый список", "Whitelist"), SettingsText.apps(whitelist.size)) {
                WhitelistSection(
                    entries = whitelist,
                    candidates = vm::candidates,
                    onAdd = { vm.setWhitelisted(it, true) },
                    onRemove = { vm.setWhitelisted(it, false) },
                    onReset = vm::resetWhitelist,
                )
            }
            val frozenList by vm.frozenEntries.collectAsStateWithLifecycle()
            Block(SettingsBlock.FROZEN, tr("Заморозка", "Freezing"), SettingsText.apps(frozenList.size)) {
                Text(
                    tr(
                        "Замороженное приложение отключено системой, но не удалено: его не видно в списке приложений, оно не запускается, не работает в фоне и не занимает память. Данные и настройки сохраняются, после разморозки оно работает как раньше. " +
                            "Заморозить: «Приложения» → нажмите на приложение → «Заморозить» (только в полном режиме). Системные приложения, приложения машины, лаунчер, клавиатуру и белый список заморозить нельзя.",
                        "A frozen app is disabled by the system but not uninstalled: it is hidden from the app list, does not start, does not run in the background and takes no memory. Its data and settings are kept; after unfreezing it works as before. " +
                            "To freeze: Apps → tap the app → Freeze (full mode only). System and car apps, the launcher, the keyboard and the whitelist cannot be frozen.",
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                frozenList.forEach { (pkg, label) ->
                    Row(Modifier.fillMaxWidth().heightIn(min = MinTouch), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(label)
                            if (label != pkg) Text(pkg, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        androidx.compose.material3.TextButton(onClick = { vm.unfreeze(pkg, label, open = false) }, enabled = full && !unfreezing, modifier = Modifier.heightIn(min = MinTouch)) {
                            Text(tr("Разморозить", "Unfreeze"))
                        }
                        OutlinedButton(onClick = { vm.unfreeze(pkg, label, open = true) }, enabled = full && !unfreezing, modifier = Modifier.heightIn(min = MinTouch)) {
                            Text(tr("Разморозить и открыть", "Unfreeze and open"))
                        }
                    }
                }
                if (frozenList.isNotEmpty()) {
                    OutlinedButton(onClick = vm::unfreezeAll, enabled = full && !unfreezing, modifier = Modifier.heightIn(min = MinTouch)) { Text(tr("Разморозить всё", "Unfreeze all")) }
                }
            }
            Block(SettingsBlock.TRANSFER, tr("Перенос настроек", "Transfer settings"), Summary("")) { BackupSection(vm) }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }
}

@Composable
internal fun SwitchRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = MinTouch), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title)
            Text(subtitle, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
