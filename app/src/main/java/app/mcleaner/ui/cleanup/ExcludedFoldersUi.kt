package app.mcleaner.ui.cleanup

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.mcleaner.core.i18n.tr
import app.mcleaner.core.junk.ExcludedFolders
import app.mcleaner.ui.common.MinTouch
import app.mcleaner.ui.theme.Palette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files

/** One line on the Cleanup screen: how many folders are kept out of cleanup, and the way to manage them. */
@Composable
fun ExcludedFoldersCard(count: Int, onManage: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surface)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Outlined.Folder, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(12.dp))
        Text(
            tr("Папки, исключённые из очистки: $count", "Folders excluded from cleanup: $count"),
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(12.dp))
        OutlinedButton(onClick = onManage, modifier = Modifier.heightIn(min = MinTouch)) { Text(tr("Управление", "Manage")) }
    }
}

/**
 * The list of excluded [folders], and the picker that adds to it. One dialog for both: the picker replaces
 * the list while it is open, so there is never a dialog on top of a dialog.
 */
@Composable
fun ExcludedFoldersDialog(
    folders: List<String>,
    root: File,
    onAdd: (String) -> Unit,
    onRemove: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var browsing by rememberSaveable { mutableStateOf<String?>(null) }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        // Head unit screens are only ~720 px tall: the list shrinks instead of the dialog running off the screen.
        Box(Modifier.fillMaxSize().systemBarsPadding().imePadding().padding(12.dp), contentAlignment = Alignment.Center) {
            Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surface, modifier = Modifier.widthIn(max = 720.dp)) {
                val dir = browsing
                if (dir == null) {
                    FolderList(folders, root, onRemove, onAdd = { browsing = root.path }, onClose = onDismiss)
                } else {
                    FolderPicker(
                        dir = File(dir),
                        root = root,
                        excluded = folders.toSet(),
                        onOpen = { browsing = it.path },
                        onAdd = onAdd,
                        onBack = { browsing = null },
                    )
                }
            }
        }
    }
}

@Composable
private fun FolderList(folders: List<String>, root: File, onRemove: (String) -> Unit, onAdd: () -> Unit, onClose: () -> Unit) {
    Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(tr("Исключённые папки", "Excluded folders"), style = MaterialTheme.typography.titleLarge)
        Text(
            tr(
                "Файлы в этих папках очистка не показывает и не удаляет. На белый список приложений это не влияет.",
                "Cleanup never lists or deletes files in these folders. The whitelist of apps is not affected.",
            ),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (folders.isEmpty()) {
            Text(tr("Папок пока нет", "No folders yet"), color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(max = 380.dp)) {
                items(folders, key = { it }) { path ->
                    val shown = shownPath(path, root)
                    Row(Modifier.fillMaxWidth().heightIn(min = MinTouch), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Outlined.Folder, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(
                            shown,
                            fontSize = 14.sp,
                            maxLines = 1,
                            overflow = TextOverflow.MiddleEllipsis,
                            style = ltr(),
                            modifier = Modifier.weight(1f).padding(horizontal = 12.dp),
                        )
                        IconButton(onClick = { onRemove(path) }, modifier = Modifier.size(MinTouch)) {
                            Icon(Icons.Outlined.Close, contentDescription = tr("Убрать $shown из исключений", "Remove $shown from exclusions"))
                        }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
                }
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(onClick = onAdd, modifier = Modifier.heightIn(min = MinTouch)) {
                Icon(Icons.Outlined.CreateNewFolder, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(tr("Добавить папку", "Add folder"))
            }
            Spacer(Modifier.weight(1f))
            TextButton(onClick = onClose, modifier = Modifier.heightIn(min = MinTouch)) { Text(tr("Готово", "Done")) }
        }
    }
}

/** What a folder holds, or null when the app cannot open it. */
private class Listing(val folders: List<File>?)

@Composable
private fun FolderPicker(
    dir: File,
    root: File,
    excluded: Set<String>,
    onOpen: (File) -> Unit,
    onAdd: (String) -> Unit,
    onBack: () -> Unit,
) {
    val listing by produceState<Listing?>(initialValue = null, dir) {
        value = null
        value = withContext(Dispatchers.IO) {
            Listing(
                dir.listFiles()
                    ?.filter { it.isDirectory && !Files.isSymbolicLink(it.toPath()) }
                    ?.sortedBy { it.name.lowercase() },
            )
        }
    }
    val atRoot = dir.path == root.path || dir.parentFile == null
    Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(tr("Добавить папку", "Add folder"), style = MaterialTheme.typography.titleLarge)
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { dir.parentFile?.let(onOpen) }, enabled = !atRoot, modifier = Modifier.size(MinTouch)) {
                Icon(Icons.Outlined.ArrowUpward, contentDescription = tr("Вверх", "Up"))
            }
            Text(
                shownPath(dir.path, root),
                maxLines = 1,
                overflow = TextOverflow.MiddleEllipsis,
                style = ltr(),
                modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
            )
        }
        val l = listing
        when {
            l == null -> CircularProgressIndicator(Modifier.size(28.dp))
            l.folders == null -> Text(
                tr("Не удалось открыть папку. Сначала выдайте доступ ко всем файлам.", "Can't open this folder. Grant access to all files first."),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            l.folders.isEmpty() -> Text(tr("Подпапок нет", "No subfolders"), color = MaterialTheme.colorScheme.onSurfaceVariant)
            else -> LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(max = 380.dp)) {
                items(l.folders, key = { it.path }) { child ->
                    val done = ExcludedFolders.isCovered(excluded, child.path)
                    Row(
                        Modifier.fillMaxWidth().clickable { onOpen(child) }.heightIn(min = MinTouch).padding(start = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Outlined.Folder, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(
                            child.name,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = ltr(),
                            modifier = Modifier.weight(1f).padding(horizontal = 12.dp),
                        )
                        if (done) {
                            Icon(
                                Icons.Outlined.Check,
                                contentDescription = tr("Уже исключена", "Already excluded"),
                                tint = Palette.Good,
                                modifier = Modifier.padding(end = 16.dp),
                            )
                        } else {
                            IconButton(onClick = { onAdd(child.path) }, modifier = Modifier.size(MinTouch)) {
                                Icon(Icons.Outlined.Add, contentDescription = tr("Исключить ${child.name}", "Exclude ${child.name}"))
                            }
                        }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = onBack, modifier = Modifier.heightIn(min = MinTouch)) { Text(tr("Назад к списку", "Back to the list")) }
        }
    }
}

/** A path as the Cleanup list shows it: without the storage root. */
private fun shownPath(path: String, root: File): String = path.removePrefix(root.path).ifEmpty { "/" }

/** Paths read left to right whatever the app language is. */
@Composable
private fun ltr(): TextStyle = LocalTextStyle.current.copy(textDirection = TextDirection.Ltr)
