package app.mcleaner.ui.icons

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Android
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mcleaner.core.i18n.tr
import app.mcleaner.core.launcher.IconSort
import app.mcleaner.core.launcher.LayoutCopy
import app.mcleaner.core.launcher.PaneGrid
import app.mcleaner.data.IconApp
import app.mcleaner.domain.WatchState
import app.mcleaner.ui.common.Formatters
import app.mcleaner.ui.common.MinTouch
import app.mcleaner.ui.common.containerViewModel
import app.mcleaner.ui.theme.Palette
import kotlin.math.roundToInt

/**
 * «Иконки лаунчера»: the car launcher's all-apps window, page by page, 6×2 icons on each. An icon is dragged, or tapped
 * and then its new cell tapped; the icons on the way shift towards the nearest free cell, onto the next page if need be.
 */
@Composable
fun LauncherIconsPane(modifier: Modifier = Modifier) {
    val vm = containerViewModel { IconsViewModel(it) }
    val ui by vm.ui.collectAsStateWithLifecycle()
    val watch by vm.watch.collectAsStateWithLifecycle()
    val keepFirstPage by vm.keepFirstPage.collectAsStateWithLifecycle()
    var confirm by remember { mutableStateOf<Confirm?>(null) }

    Column(modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        WatchPlate(watch, onUndo = { confirm = Confirm.UNDO })
        if (ui.grid == null) ui.message?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
        when {
            ui.problem != null -> Text(
                when (ui.problem) {
                    IconsProblem.NO_ROOT -> tr("Порядок иконок лежит в закрытой папке лаунчера, на этой магнитоле доступа к ней нет.", "The icon order is in the launcher's private folder, which cannot be opened on this head unit.")
                    IconsProblem.NO_LAUNCHER -> tr("Лаунчер магнитолы (ecarx.launcher3) не найден или ещё ни разу не открывал окно приложений.", "The head unit's launcher (ecarx.launcher3) was not found or has never opened its all-apps window.")
                    else -> tr("Не удалось прочитать раскладку лаунчера. Подробности — в «Журнале».", "Could not read the launcher's layout. See the Journal.")
                },
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(16.dp),
            )
            ui.grid == null -> Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            else -> {
                val notes = listOfNotNull(
                    tr("Перетащите иконку или нажмите на неё, а затем на новое место.", "Drag an icon, or tap it and then its new place."),
                    ui.leftovers.takeIf { it.isNotEmpty() }?.let { IconTexts.leftovers(it.values) },
                    ui.hidden.takeIf { it.isNotEmpty() }?.let { IconTexts.hidden(it.values) },
                    ui.shared.takeIf { it.isNotEmpty() }?.let { IconTexts.shared(it) },
                    ui.files?.takeIf { it.manyOldCopies }?.oldCopies?.let { IconTexts.oldCopies(it) },
                )
                ui.message?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
                notes.forEach { Text(it, fontSize = 14.sp, lineHeight = 17.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                EditorGrid(ui.grid!!, ui.apps, ui.picked, onMove = vm::move, onTap = vm::tap, modifier = Modifier.fillMaxWidth().weight(1f))
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val idle = ui.busy == null && ui.grid != null
            SortMenu(enabled = idle, keepFirstPage = keepFirstPage, onKeep = vm::toggleKeepFirstPage, onSort = vm::sort)
            OutlinedButton(onClick = vm::reset, enabled = idle && ui.changed, modifier = Modifier.heightIn(min = MinTouch)) { Text(tr("Как в лаунчере", "As in the launcher")) }
            Spacer(Modifier.weight(1f))
            if (ui.busy != null) CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 3.dp)
            OutlinedButton(onClick = vm::save, enabled = idle, modifier = Modifier.heightIn(min = MinTouch)) { Text(tr("Сохранить раскладку", "Save layout")) }
            OutlinedButton(onClick = { confirm = Confirm.RESTORE }, enabled = idle && LayoutCopy.SAVED in ui.copies, modifier = Modifier.heightIn(min = MinTouch)) {
                Text(tr("Вернуть раскладку", "Restore layout"))
            }
            Button(onClick = { confirm = Confirm.APPLY }, enabled = ui.canApply, modifier = Modifier.heightIn(min = MinTouch)) { Text(tr("Применить", "Apply")) }
        }
        ui.copies[LayoutCopy.SAVED]?.let {
            Text(tr("Сохранённая раскладка: ${Formatters.dateTime(it * 1000)}", "Saved layout: ${Formatters.dateTime(it * 1000)}"), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }

    confirm?.let { c ->
        val (title, text, button) = when (c) {
            Confirm.APPLY -> Triple(
                tr("Применить порядок иконок?", "Apply the icon order?"),
                tr(
                    "MCleaner сохранит всю раскладку, закроет только окно приложений лаунчера (сам лаунчер и остальные приложения не трогаются), запишет новые места иконок" +
                        (if (ui.files?.manyOldCopies == true) " и уберёт из базы лаунчера старые копии раскладки" else "") +
                        ". Окно прочитает новый порядок, когда вы его откроете. Если оно покажет другой порядок или упадёт, MCleaner сам вернёт прежнюю раскладку.",
                    "MCleaner saves the whole layout, closes only the launcher's all-apps window (the launcher itself and other apps are not touched), writes the new places" +
                        (if (ui.files?.manyOldCopies == true) " and removes old copies of the layout from the launcher's base" else "") +
                        ". The window reads the new order when you open it. If it shows another order or crashes, MCleaner puts the previous layout back by itself.",
                ),
                tr("Применить", "Apply"),
            )
            Confirm.RESTORE -> Triple(
                tr("Вернуть сохранённую раскладку?", "Restore the saved layout?"),
                tr(
                    "Окно приложений лаунчера будет закрыто, и в нём будет раскладка от ${ui.copies[LayoutCopy.SAVED]?.let { Formatters.dateTime(it * 1000) } ?: "—"}.",
                    "The launcher's all-apps window is closed and gets the layout of ${ui.copies[LayoutCopy.SAVED]?.let { Formatters.dateTime(it * 1000) } ?: "—"}.",
                ),
                tr("Вернуть", "Restore"),
            )
            Confirm.UNDO -> Triple(
                tr("Вернуть как было?", "Undo?"),
                tr("Окно приложений получит раскладку, которая была до последнего «Применить».", "The all-apps window gets the layout it had before the last «Apply»."),
                tr("Вернуть", "Undo"),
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
                            Confirm.APPLY -> vm.apply()
                            Confirm.RESTORE -> vm.restoreSaved()
                            Confirm.UNDO -> vm.undo()
                        }
                    },
                    modifier = Modifier.heightIn(min = MinTouch),
                ) { Text(button) }
            },
            dismissButton = { TextButton(onClick = { confirm = null }, modifier = Modifier.heightIn(min = MinTouch)) { Text(tr("Отмена", "Cancel")) } },
        )
    }
}

/** «Упорядочить»: the ready orders, and whether the first page stays as it is. */
@Composable
private fun SortMenu(enabled: Boolean, keepFirstPage: Boolean, onKeep: () -> Unit, onSort: (IconSort) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { open = true }, enabled = enabled, modifier = Modifier.heightIn(min = MinTouch)) {
            Text(tr("Упорядочить", "Sort"))
            Icon(Icons.Outlined.ArrowDropDown, contentDescription = null)
        }
        DropdownMenu(
            expanded = open,
            onDismissRequest = { open = false },
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)),
        ) {
            DropdownMenuItem(
                text = { MenuText(tr("Не трогать первую страницу", "Keep the first page"), tr("порядок меняется со второй", "sorting starts from the second")) },
                leadingIcon = { Checkbox(checked = keepFirstPage, onCheckedChange = null) },
                onClick = onKeep,
                modifier = Modifier.heightIn(min = MinTouch),
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.3f))
            IconSort.entries.forEach { s ->
                DropdownMenuItem(
                    text = { MenuText(IconTexts.sort(s), IconTexts.sortHint(s)) },
                    onClick = { open = false; onSort(s) },
                    modifier = Modifier.heightIn(min = MinTouch),
                )
            }
        }
    }
}

@Composable
private fun MenuText(title: String, hint: String) {
    Column {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        Text(hint, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private enum class Confirm { APPLY, RESTORE, UNDO }

@Composable
private fun WatchPlate(state: WatchState, onUndo: () -> Unit) {
    val (text, color) = when (state) {
        WatchState.Idle -> return
        is WatchState.Waiting -> (
            if (state.watching) tr("Новый порядок записан. Откройте окно приложений («4 квадратика»): MCleaner проверит, что он встал, и при сбое сам вернёт прежний.", "The new order is written. Open the all-apps window («4 squares»): MCleaner checks it and puts the old one back if it fails.")
            else tr("Новый порядок записан, окно приложений ещё не открывали.", "The new order is written; the all-apps window has not been opened yet.")
            ) to MaterialTheme.colorScheme.primary
        WatchState.Loading -> tr("Окно приложений запускается, MCleaner проверяет порядок…", "The all-apps window is starting, MCleaner checks the order…") to MaterialTheme.colorScheme.primary
        is WatchState.Done -> tr("Окно приложений показывает новый порядок.", "The all-apps window shows the new order.") to Palette.Good
        is WatchState.RolledBack -> IconTexts.rolledBack(state) to Palette.Bad
    }
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(color.copy(alpha = 0.12f)).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(text, Modifier.weight(1f))
        if (state is WatchState.Waiting || state is WatchState.Loading || state is WatchState.Done) {
            OutlinedButton(onClick = onUndo, modifier = Modifier.heightIn(min = MinTouch)) { Text(tr("Вернуть как было", "Undo")) }
        }
    }
}

/** The pages side by side, as many in a row as gives the largest cells. */
@Composable
private fun EditorGrid(
    grid: PaneGrid,
    apps: Map<String, IconApp>,
    picked: String?,
    onMove: (String, Int) -> Unit,
    onTap: (Int) -> Unit,
    modifier: Modifier,
) {
    val cells = remember { mutableStateMapOf<Int, Rect>() }
    var origin by remember { mutableStateOf(Offset.Zero) }
    var dragKey by remember { mutableStateOf<String?>(null) }
    var dragAt by remember { mutableStateOf(Offset.Zero) }
    val over = dragKey?.let { cells.entries.firstOrNull { (_, r) -> r.contains(dragAt) }?.key }
    BoxWithConstraints(modifier.onGloballyPositioned { origin = it.positionInRoot() }) {
        val gap = 12.dp
        val label = 22.dp
        // As many pages side by side as gives the largest cells.
        fun cellFor(perRow: Int): Dp {
            val pageRows = (grid.screens.size + perRow - 1) / perRow
            val byWidth = (maxWidth - gap * (perRow - 1) - 16.dp * perRow) / (grid.cols * perRow)
            val byHeight = (maxHeight - (label + 16.dp + gap) * pageRows) / (grid.rows * pageRows)
            return minOf(byWidth, byHeight)
        }
        val pagesPerRow = (1..grid.screens.size.coerceAtLeast(1)).maxBy { cellFor(it) }
        val cell: Dp = cellFor(pagesPerRow).coerceIn(40.dp, 132.dp)
        Column(verticalArrangement = Arrangement.spacedBy(gap)) {
            grid.screens.indices.chunked(pagesPerRow).forEach { pages ->
                Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                    pages.forEach { page ->
                        Column(
                            Modifier.clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surface).padding(8.dp),
                        ) {
                            Text(tr("Страница ${page + 1}", "Page ${page + 1}"), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.heightIn(min = label - 6.dp))
                            for (y in 0 until grid.rows) {
                                Row {
                                    for (x in 0 until grid.cols) {
                                        val index = page * grid.perPage + y * grid.cols + x
                                        val key = grid.slots[index]
                                        Cell(
                                            key = key,
                                            app = key?.let { apps[it] },
                                            size = cell,
                                            picked = key != null && key == picked,
                                            target = index == over || (picked != null && key == null),
                                            dragged = key != null && key == dragKey,
                                            modifier = Modifier
                                                .onGloballyPositioned { cells[index] = it.boundsInRoot() }
                                                .clickable { onTap(index) }
                                                .then(
                                                    if (key == null) Modifier else Modifier.pointerInput(key, index) {
                                                        detectDragGestures(
                                                            onDragStart = { at -> dragKey = key; dragAt = (cells[index]?.topLeft ?: Offset.Zero) + at },
                                                            onDrag = { change, d -> change.consume(); dragAt += d },
                                                            onDragEnd = {
                                                                val to = cells.entries.firstOrNull { (_, r) -> r.contains(dragAt) }?.key
                                                                if (to != null) onMove(key, to)
                                                                dragKey = null
                                                            },
                                                            onDragCancel = { dragKey = null },
                                                        )
                                                    },
                                                ),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        dragKey?.let { key ->
            val px = with(LocalDensity.current) { cell.toPx() }
            Box(Modifier.offset { IntOffset((dragAt.x - origin.x - px / 2).roundToInt(), (dragAt.y - origin.y - px / 2).roundToInt()) }) {
                Cell(key, apps[key], cell, picked = true, target = false, dragged = false, modifier = Modifier.alpha(0.85f))
            }
        }
    }
}

@Composable
private fun Cell(key: String?, app: IconApp?, size: Dp, picked: Boolean, target: Boolean, dragged: Boolean, modifier: Modifier) {
    val border = when {
        picked -> BorderStroke(3.dp, MaterialTheme.colorScheme.primary)
        target -> BorderStroke(2.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.6f))
        else -> BorderStroke(1.dp, MaterialTheme.colorScheme.surfaceVariant)
    }
    Column(
        modifier.size(size).padding(2.dp).clip(RoundedCornerShape(10.dp)).border(border, RoundedCornerShape(10.dp))
            .background(if (picked) MaterialTheme.colorScheme.primary.copy(alpha = 0.15f) else MaterialTheme.colorScheme.background)
            .alpha(if (dragged) 0.3f else 1f)
            .padding(4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        if (key == null) return@Column
        val iconSize = size * 0.48f
        val bmp = app?.icon
        if (bmp != null) Image(bmp, contentDescription = null, modifier = Modifier.size(iconSize))
        else Icon(Icons.Outlined.Android, contentDescription = null, modifier = Modifier.size(iconSize), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            app?.label ?: key,
            fontSize = if (size < 80.dp) 10.sp else 12.sp,
            maxLines = 2,
            lineHeight = if (size < 80.dp) 11.sp else 13.sp,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
    }
}
