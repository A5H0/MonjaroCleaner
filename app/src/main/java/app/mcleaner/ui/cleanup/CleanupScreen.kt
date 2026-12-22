package app.mcleaner.ui.cleanup

import app.mcleaner.core.i18n.tr
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Switch
import androidx.compose.material3.TriStateCheckbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.sp
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mcleaner.core.junk.AutoCleanFrequency
import app.mcleaner.core.junk.CategoryState
import app.mcleaner.core.junk.JunkCategory
import app.mcleaner.core.junk.JunkSelection
import app.mcleaner.data.Settings
import app.mcleaner.privileged.ShizukuState
import app.mcleaner.ui.common.Formatters
import app.mcleaner.ui.common.MinTouch
import app.mcleaner.ui.common.PermissionPlate
import app.mcleaner.ui.common.PrimaryButton
import app.mcleaner.ui.common.SystemScreens
import app.mcleaner.ui.common.containerViewModel
import app.mcleaner.ui.theme.Palette

private const val MAX_SHOWN = 100
private const val STORAGE_PREFIX = "/storage/emulated/0"

@Composable
fun CleanupScreen() {
    val vm = containerViewModel { CleanupViewModel(it) }
    val ui by vm.ui.collectAsStateWithLifecycle()
    val shizuku by vm.shizuku.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val full = shizuku == ShizukuState.READY
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }

    LaunchedEffect(ui.message) {
        ui.message?.let {
            snackbar.showSnackbar(it)
            vm.consumeMessage()
        }
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                PrimaryButton(
                    tr("Очистить кэш всех приложений", "Clear cache of all apps"),
                    onClick = vm::clearAllCache,
                    enabled = full && !ui.busy,
                    modifier = Modifier.weight(1f),
                    icon = { Icon(Icons.Outlined.DeleteSweep, contentDescription = null) },
                )
                PrimaryButton(
                    tr("Найти мусор", "Find junk"),
                    onClick = vm::scan,
                    enabled = !ui.busy,
                    modifier = Modifier.weight(1f),
                    icon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                )
            }
            Text(
                if (full) tr("Кэш навигаторов и музыки из белого списка не трогаем, чтобы не пропали офлайн-карты и треки.", "Cache of whitelisted navigators and music is kept so offline maps and tracks are not lost.")
                else tr("Очистка кэша всех приложений доступна в полном режиме (Shizuku).", "Clearing the cache of all apps is available in full mode (Shizuku)."),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (!full && !vm.hasFileAccess()) {
                PermissionPlate(tr("Чтобы искать и удалять мусор, нужен доступ ко всем файлам.", "Access to all files is needed to find and delete junk."), tr("Выдать доступ", "Grant access")) {
                    SystemScreens.allFilesAccess(context)
                }
            }
            if (ui.busy) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    CircularProgressIndicator(Modifier.size(28.dp))
                    Text(if (ui.waitingForAuto) tr("Идёт автоочистка, подождите…", "Automatic cleanup is running, please wait…") else tr("Работаю…", "Working…"))
                }
            }
            if (!ui.scanned) AutoCleanCard(settings, full, vm)
            if (ui.scanned) {
                if (ui.junk.isEmpty()) {
                    Text(tr("Мусора не найдено", "No junk found"), style = MaterialTheme.typography.titleMedium)
                } else {
                    JunkCategory.entries.filter { it in ui.junk }.forEach { cat ->
                        val items = ui.junk[cat].orEmpty()
                        var expanded by rememberSaveable(cat) { mutableStateOf(false) }
                        Column(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                                .background(MaterialTheme.colorScheme.surface),
                        ) {
                            val state = when (JunkSelection.state(cat, ui.junk, ui.selected)) {
                                CategoryState.ALL -> ToggleableState.On
                                CategoryState.SOME -> ToggleableState.Indeterminate
                                CategoryState.NONE -> ToggleableState.Off
                            }
                            val chosen = items.filter { it.path in ui.selected }
                            Row(
                                Modifier.fillMaxWidth().clickable { vm.toggleCategory(cat) }
                                    .heightIn(min = MinTouch).padding(horizontal = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                TriStateCheckbox(state = state, onClick = { vm.toggleCategory(cat) })
                                Column(Modifier.weight(1f)) {
                                    Text(cat.title)
                                    if (cat == JunkCategory.APK) {
                                        Text(tr("Проверьте: возможно, это нужные установщики", "Check first: these may be installers you need"), color = Palette.Warn)
                                    }
                                    categoryHint(cat)?.let { Text(it, color = Palette.Warn) }
                                    if (cat == JunkCategory.KEPT_DATA) {
                                        Text(tr("Android хранит их, чтобы приложение можно было вернуть (например, системное, убранное через ADB). Вернёте — эти папки пригодятся", "Android keeps these so the app can come back (e.g. a system app removed over ADB). If you bring it back, these folders are used again"), color = Palette.Warn)
                                    }
                                    if (cat == JunkCategory.LEFTOVERS) {
                                        Text(tr("Папки, для которых не найдено установленное приложение. Внутри могут быть ваши файлы (карты, музыка) — проверьте", "Folders with no installed app found. They may hold your files (maps, music) — check first"), color = Palette.Warn)
                                    }
                                }
                                Text(
                                    if (chosen.size == items.size || chosen.isEmpty()) tr("${items.size} шт. · ${Formatters.bytes(items.sumOf { it.sizeBytes })}", "${items.size} items · ${Formatters.bytes(items.sumOf { it.sizeBytes })}")
                                    else tr("выбрано ${chosen.size} из ${items.size} · ${Formatters.bytes(chosen.sumOf { it.sizeBytes })}", "selected ${chosen.size} of ${items.size} · ${Formatters.bytes(chosen.sumOf { it.sizeBytes })}"),
                                )
                                TextButton(onClick = { expanded = !expanded }, modifier = Modifier.heightIn(min = MinTouch)) {
                                    Text(if (expanded) tr("Скрыть", "Hide") else tr("Выбрать файлы", "Select files"))
                                }
                            }
                            if (expanded) {
                                Column(Modifier.padding(start = 36.dp, end = 12.dp, bottom = 12.dp)) {
                                    // The header checkbox does the same, but is easy to miss.
                                    TextButton(onClick = { vm.toggleCategory(cat) }, modifier = Modifier.heightIn(min = MinTouch)) {
                                        Text(if (state == ToggleableState.On) tr("Снять все", "Select none") else tr("Выбрать все", "Select all"))
                                    }
                                    // Leftovers are whole folders: every one is shown, none is picked unseen.
                                    val shown = if (cat == JunkCategory.LEFTOVERS || cat == JunkCategory.KEPT_DATA) items.size else MAX_SHOWN
                                    items.take(shown).forEach { item ->
                                        Row(
                                            Modifier.fillMaxWidth().clickable { vm.toggleItem(item.path) }.heightIn(min = 48.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Checkbox(checked = item.path in ui.selected, onCheckedChange = { vm.toggleItem(item.path) })
                                            Text(
                                                item.path.removePrefix(STORAGE_PREFIX),
                                                fontSize = 14.sp,
                                                maxLines = 1,
                                                overflow = TextOverflow.MiddleEllipsis,
                                                modifier = Modifier.weight(1f),
                                            )
                                            Text(
                                                Formatters.bytes(item.sizeBytes),
                                                fontSize = 14.sp,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.padding(start = 12.dp),
                                            )
                                        }
                                    }
                                    if (items.size > shown) {
                                        Text(
                                            tr("…и ещё ${items.size - MAX_SHOWN}: их выбор меняется галочкой категории", "…and ${items.size - MAX_SHOWN} more: toggled with the category checkbox"),
                                            fontSize = 14.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }
                    }
                    Button(
                        onClick = vm::askDelete,
                        enabled = ui.selectedItems.isNotEmpty() && !ui.busy,
                        modifier = Modifier.heightIn(min = MinTouch),
                    ) { Text(tr("Удалить выбранное (${Formatters.bytes(ui.selectedBytes)})", "Delete selected (${Formatters.bytes(ui.selectedBytes)})")) }
                }
                // Below the list: the found junk is what the user came for.
                AutoCleanCard(settings, full, vm)
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }

    if (ui.askTrimAll) {
        AlertDialog(
            onDismissRequest = vm::dismissTrimAll,
            title = { Text(tr("Внутренний кэш — только целиком", "Internal cache — all or nothing")) },
            text = {
                val ext = ui.externalCleared
                Text(
                    (if (ext != null) tr(
                        "Внешний кэш очищен поштучно, кроме белого списка: ${ext.apps} прилож., ${Formatters.bytes(ext.bytes)}.\n\n",
                        "External cache cleared per app, whitelist kept: ${ext.apps} apps, ${Formatters.bytes(ext.bytes)}.\n\n",
                    ) else "") + tr(
                        "Внутренний кэш по одному приложению Android 8+ разрешает чистить только системе (нужно разрешение прошивки, у ADB и Shizuku его нет). " +
                            "Можно очистить внутренний кэш всех приложений сразу — включая навигатор, музыку и приложения машины, офлайн-карты могут скачаться заново. " +
                            "Или очистить кэш отдельного приложения в его системной карточке: «Хранилище» → «Очистить кэш».",
                        "Android 8+ lets only the system clear one app's internal cache (a firmware permission ADB and Shizuku don't have). " +
                            "You can clear the internal cache of all apps at once — including navigator, music and car apps, offline maps may need re-downloading. " +
                            "Or clear a single app's cache in its system page: Storage → Clear cache.",
                    ),
                )
            },
            confirmButton = { TextButton(onClick = vm::confirmTrimAll) { Text(tr("Очистить внутренний у всех", "Clear internal for all")) } },
            dismissButton = { OutlinedButton(onClick = vm::dismissTrimAll) { Text(tr("Отмена", "Cancel")) } },
        )
    }
    if (ui.confirmDelete) {
        AlertDialog(
            onDismissRequest = vm::dismissDelete,
            title = { Text(tr("Удалить файлы?", "Delete files?")) },
            text = { Text(JunkSelection.deletePrompt(ui.selectedItems, Formatters.bytes(ui.selectedBytes))) },
            confirmButton = { TextButton(onClick = vm::delete) { Text(tr("Удалить", "Delete")) } },
            dismissButton = { OutlinedButton(onClick = vm::dismissDelete) { Text(tr("Отмена", "Cancel")) } },
        )
    }
}

private fun categoryHint(cat: JunkCategory): String? = when (cat) {
    JunkCategory.TRASH -> tr("Файлы из корзин и найденные после сбоя питания. Среди них могут быть нужные — проверьте", "Files from trash folders and ones recovered after a power loss. Some may be wanted — check first")
    JunkCategory.SYSTEM_LOGS -> tr("Старше суток. Нужны, только если вы или дилер разбираете неисправность магнитолы", "Older than a day. Only needed while you or the dealer look into a head unit fault")
    JunkCategory.NET_CAPTURES -> tr("Старше суток. Кто их пишет, пока неизвестно — удаляйте, если не ведёте такую запись сами", "Older than a day. What writes them is not known yet — delete them unless you record traffic yourself")
    else -> null
}

/** «Чистить мусор автоматически»: how often, whether system logs go too, and how the last run went. */
@Composable
private fun AutoCleanCard(settings: Settings?, full: Boolean, vm: CleanupViewModel) {
    val s = settings ?: return
    val on = s.autoClean != AutoCleanFrequency.OFF
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surface).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(tr("Чистить мусор автоматически", "Clean junk automatically"), style = MaterialTheme.typography.titleMedium)
        Text(
            tr(
                "Логи, временные файлы, миниатюры и пустые папки старше суток. APK, корзины, остатки приложений, белый список и приложения машины не трогаем. " +
                    "Не раньше чем через 10 минут после включения магнитолы, нужен Shizuku.",
                "Logs, temporary files, thumbnails and empty folders older than a day. APKs, trash, app leftovers, the whitelist and car apps are left alone. " +
                    "Not earlier than 10 minutes after the head unit starts, needs Shizuku.",
            ),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AutoCleanFrequency.entries.forEach { f ->
                FilterChip(
                    selected = s.autoClean == f,
                    onClick = { if (s.autoClean != f) vm.setAutoClean(f) },
                    label = { Text(f.label) },
                    modifier = Modifier.heightIn(min = MinTouch),
                )
            }
        }
        if (on) {
            Row(
                Modifier.fillMaxWidth().clickable { vm.setAutoCleanSystemLogs(!s.autoCleanSystemLogs) }.heightIn(min = MinTouch),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(tr("И старые логи системы", "Old system logs too"))
                    Text(
                        tr(
                            "Журналы прошивки, отчёты о зависаниях и падениях старше суток. Вернуть их нельзя: выключите перед визитом к дилеру.",
                            "Firmware logs, freeze and crash reports older than a day. They cannot be restored: turn this off before a dealer visit.",
                        ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = s.autoCleanSystemLogs, onCheckedChange = vm::setAutoCleanSystemLogs)
            }
            if (!full) Text(tr("Сейчас Shizuku не активен — очистка подождёт.", "Shizuku is not active now — the cleanup will wait."), color = Palette.Warn)
        }
        val last = s.lastAutoClean
        if (last != null) {
            Text(
                tr("Последняя автоочистка: ", "Last automatic cleanup: ") + Formatters.dateTime(last.timeMs) + " — " + last.text(Formatters::size),
                color = if (last.error != null) Palette.Warn else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else if (on) {
            Text(tr("Последняя автоочистка: ещё не было", "Last automatic cleanup: none yet"), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
