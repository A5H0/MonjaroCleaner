package app.mcleaner.ui.apps

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import app.mcleaner.core.i18n.tr
import app.mcleaner.core.model.AppInfo
import app.mcleaner.ui.common.Formatters
import app.mcleaner.ui.common.MinTouch
import app.mcleaner.ui.theme.Palette

/**
 * «Удалить» from the app card: names the app, says its data goes too, offers «Сначала сохранить APK» (on by default),
 * and warns once more for a whitelisted app. Without the full mode the system dialog asks again after this one.
 */
@Composable
fun UninstallDialog(app: AppInfo, whitelisted: Boolean, full: Boolean, onConfirm: (saveFirst: Boolean) -> Unit, onDismiss: () -> Unit) {
    var saveFirst by remember { mutableStateOf(true) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr("Удалить «${app.label}»?", "Uninstall «${app.label}»?")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    tr(
                        "Приложение ${app.packageName} будет удалено вместе с его данными: настройками, входом в аккаунт, загруженными файлами. Вернуть их не получится.",
                        "${app.packageName} will be uninstalled together with its data: settings, sign-in, downloaded files. They cannot be brought back.",
                    ),
                )
                if (whitelisted) {
                    Text(
                        tr(
                            "Это приложение в белом списке — вы отметили его как нужное. Точно удалить?",
                            "This app is in the whitelist — you marked it as needed. Uninstall anyway?",
                        ),
                        color = Palette.Warn,
                    )
                }
                if (!full) {
                    Text(
                        tr("Без полного режима удаление подтверждается ещё раз в системном окне.", "Without the full mode the system asks to confirm once more."),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Row(
                    Modifier.fillMaxWidth().heightIn(min = MinTouch).clickable { saveFirst = !saveFirst },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = saveFirst, onCheckedChange = { saveFirst = it })
                    Column {
                        Text(tr("Сначала сохранить APK", "Save the APK first"))
                        Text(
                            tr("в папку MCleaner/apk — чтобы можно было поставить обратно (без данных)", "into MCleaner/apk — to put it back later (without data)"),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 14.sp,
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(saveFirst) }, modifier = Modifier.heightIn(min = MinTouch)) {
                Text(tr("Удалить", "Uninstall"), color = Palette.Bad)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = MinTouch)) { Text(tr("Отмена", "Cancel")) }
        },
    )
}

/** What a confirmation in «Сохранённые APK» is about. */
private sealed interface SavedConfirm {
    data class Delete(val name: String) : SavedConfirm
    data class DeleteAll(val names: List<String>, val bytes: Long) : SavedConfirm
    data class Install(val name: String, val packageName: String?) : SavedConfirm
}

/** «Сохранённые APK»: the files in `MCleaner/apk` with size and date; delete one or all, reinstall in full mode. */
@Composable
fun SavedApksDialog(
    state: SavedApksUi,
    full: Boolean,
    canReinstall: (SavedApkRow) -> Boolean,
    onClose: () -> Unit,
    onDelete: (String) -> Unit,
    onDeleteAll: (List<String>) -> Unit,
    onInstall: (String) -> Unit,
    onGrantAccess: () -> Unit,
) {
    var confirm by remember { mutableStateOf<SavedConfirm?>(null) }
    AlertDialog(
        onDismissRequest = onClose,
        modifier = Modifier.fillMaxWidth(0.85f),
        properties = DialogProperties(usePlatformDefaultWidth = false),
        title = {
            Text(
                if (state.rows.isEmpty()) tr("Сохранённые APK", "Saved APKs")
                else tr("Сохранённые APK: ${state.rows.size}, ${Formatters.size(state.totalBytes)}", "Saved APKs: ${state.rows.size}, ${Formatters.size(state.totalBytes)}"),
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(tr("Папка MCleaner/apk во внутренней памяти.", "The MCleaner/apk folder in internal storage."), color = MaterialTheme.colorScheme.onSurfaceVariant)
                state.note?.let { Text(it) }
                when {
                    state.loading -> Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                    state.noAccess -> {
                        Text(tr("Нет доступа к памяти: MCleaner не видит папку.", "No storage access: MCleaner cannot see the folder."))
                        OutlinedButton(onClick = onGrantAccess, modifier = Modifier.heightIn(min = MinTouch)) { Text(tr("Выдать доступ", "Grant access")) }
                    }
                    state.rows.isEmpty() -> Text(
                        tr("Пока пусто. Сохранить APK можно в карточке приложения: «Приложения» → нажать на приложение → «Сохранить APK».", "Nothing yet. Save an APK from the app card: Apps → tap an app → Save APK."),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    else -> LazyColumn(Modifier.heightIn(max = 400.dp)) {
                        items(state.rows, key = { it.apk.name }) { row ->
                            SavedRow(row, enabled = !state.working, canInstall = full && canReinstall(row), onDelete = { confirm = SavedConfirm.Delete(row.apk.name) }, onInstall = { confirm = SavedConfirm.Install(row.apk.name, row.packageName) })
                            HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
                        }
                    }
                }
            }
        },
        confirmButton = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (state.working) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 3.dp)
                if (state.rows.isNotEmpty()) {
                    TextButton(onClick = { confirm = SavedConfirm.DeleteAll(state.rows.map { it.apk.name }, state.totalBytes) }, enabled = !state.working, modifier = Modifier.heightIn(min = MinTouch)) {
                        Text(tr("Удалить все", "Delete all"), color = if (state.working) MaterialTheme.colorScheme.onSurfaceVariant else Palette.Bad)
                    }
                }
                TextButton(onClick = onClose, modifier = Modifier.heightIn(min = MinTouch)) { Text(tr("Закрыть", "Close")) }
            }
        },
    )
    confirm?.let { c ->
        val (title, text, button) = when (c) {
            is SavedConfirm.Delete -> Triple(tr("Удалить файл?", "Delete the file?"), tr("«${c.name}» будет удалён без возможности восстановления.", "«${c.name}» will be deleted for good."), tr("Удалить", "Delete"))
            is SavedConfirm.DeleteAll -> Triple(
                tr("Удалить все сохранённые APK?", "Delete all saved APKs?"),
                tr("Файлов: ${c.names.size}, ${Formatters.size(c.bytes)}. Их нельзя будет восстановить; установленные приложения это не затронет.", "Files: ${c.names.size}, ${Formatters.size(c.bytes)}. They cannot be brought back; installed apps are not affected."),
                tr("Удалить все", "Delete all"),
            )
            is SavedConfirm.Install -> Triple(
                tr("Установить из файла?", "Install from the file?"),
                tr("«${c.name}»${c.packageName?.let { " ($it)" } ?: ""} будет установлен. Если приложение уже стоит, его данные сохранятся; более старую версию Android поставить не даст.", "«${c.name}»${c.packageName?.let { " ($it)" } ?: ""} will be installed. An app already installed keeps its data; Android refuses an older version."),
                tr("Установить", "Install"),
            )
        }
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(title) },
            text = { Text(text) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirm = null
                        when (c) {
                            is SavedConfirm.Delete -> onDelete(c.name)
                            is SavedConfirm.DeleteAll -> onDeleteAll(c.names)
                            is SavedConfirm.Install -> onInstall(c.name)
                        }
                    },
                    modifier = Modifier.heightIn(min = MinTouch),
                ) { Text(button, color = if (c is SavedConfirm.Install) MaterialTheme.colorScheme.primary else Palette.Bad) }
            },
            dismissButton = { TextButton(onClick = { confirm = null }, modifier = Modifier.heightIn(min = MinTouch)) { Text(tr("Отмена", "Cancel")) } },
        )
    }
}

@Composable
private fun SavedRow(row: SavedApkRow, enabled: Boolean, canInstall: Boolean, onDelete: () -> Unit, onInstall: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.weight(1f)) {
            Text(row.apk.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val parts = listOfNotNull(
                row.version?.let { tr("версия $it", "version $it") },
                Formatters.size(row.apk.bytes),
                Formatters.dateTime(row.apk.modifiedMs),
                if (row.apk.bundle) tr("набор APK", "APK bundle") else null,
            )
            Text(parts.joinToString(" · "), fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (canInstall) OutlinedButton(onClick = onInstall, enabled = enabled, modifier = Modifier.heightIn(min = MinTouch)) { Text(tr("Установить", "Install")) }
        OutlinedButton(onClick = onDelete, enabled = enabled, modifier = Modifier.heightIn(min = MinTouch)) { Text(tr("Удалить", "Delete")) }
    }
}
