package app.mcleaner.ui.storage

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Android
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.InsertDriveFile
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mcleaner.core.i18n.tr
import app.mcleaner.core.junk.AppStorageRow
import app.mcleaner.core.storage.AppSpace
import app.mcleaner.core.storage.FolderListing
import app.mcleaner.core.storage.StorageEntry
import app.mcleaner.core.storage.StoragePath
import app.mcleaner.core.storage.VolumeSpace
import app.mcleaner.privileged.ShizukuState
import app.mcleaner.ui.common.Formatters
import app.mcleaner.ui.common.MinTouch
import app.mcleaner.ui.common.containerViewModel
import app.mcleaner.ui.diagnostics.DiagCard
import app.mcleaner.ui.diagnostics.DiagChip
import app.mcleaner.ui.diagnostics.DiagHint
import app.mcleaner.ui.diagnostics.DiagTitle

/** «Место»: what takes the internal storage — apps (program, data, cache) and folders of /sdcard. Read-only. */
@Composable
fun StorageScreen() {
    val vm = containerViewModel { StorageViewModel(it) }
    val ui by vm.ui.collectAsStateWithLifecycle()
    val shizuku by vm.shizuku.collectAsStateWithLifecycle()
    val full = shizuku == ShizukuState.READY
    LaunchedEffect(full) { vm.onShown(full) }

    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DiagChip(ui.view == StorageView.APPS, tr("Приложения", "Apps")) { vm.setView(StorageView.APPS) }
            DiagChip(ui.view == StorageView.FOLDERS, tr("Папки", "Folders")) { vm.setView(StorageView.FOLDERS) }
            Spacer(Modifier.width(8.dp))
            VolumeHeader(ui.volume, Modifier.weight(1f))
            val busy = if (ui.view == StorageView.APPS) ui.appsLoading else ui.countingHere
            OutlinedButton(vm::refresh, Modifier.heightIn(min = MinTouch), enabled = !busy) {
                Text(if (busy) tr("Считаю…", "Counting…") else tr("Обновить", "Refresh"))
            }
        }
        Box(Modifier.weight(1f)) {
            when (ui.view) {
                StorageView.APPS -> AppsView(ui, vm)
                StorageView.FOLDERS -> FoldersView(ui, vm, full)
            }
        }
    }
}

/** «Внутренняя память: занято 21 ГБ из 32 ГБ, свободно 11 ГБ» with a bar. */
@Composable
private fun VolumeHeader(v: VolumeSpace?, modifier: Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (v == null) return@Column
        Text(
            tr(
                "Внутренняя память: занято ${Formatters.bytes(v.usedBytes)} из ${Formatters.bytes(v.totalBytes)}, свободно ${Formatters.bytes(v.freeBytes)}",
                "Internal storage: ${Formatters.bytes(v.usedBytes)} used of ${Formatters.bytes(v.totalBytes)}, ${Formatters.bytes(v.freeBytes)} free",
            ),
            fontSize = 15.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        ShareBar(AppSpace.share(v.usedBytes, v.totalBytes), Modifier.fillMaxWidth(), height = 8)
    }
}

// ---------------------------------------------------------------- apps

@Composable
private fun AppsView(ui: StorageUi, vm: StorageViewModel) {
    val used = ui.volume?.usedBytes ?: 0L
    val selected = remember(ui.apps, ui.selectedApp) { ui.apps.firstOrNull { it.packageName == ui.selectedApp } }
    val unknown = ui.appsLoaded && ui.apps.isNotEmpty() && ui.apps.all { AppSpace.total(it) == null }
    // How many other listed packages report the same storage (a shared UID).
    val sharing = remember(ui.apps, ui.uidOf) {
        ui.apps.groupBy { ui.uidOf[it.packageName] }.filterKeys { it != null }.values
            .flatMap { group -> group.map { it.packageName to group.size - 1 } }.toMap()
    }
    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        DiagCard(Modifier.weight(1.4f).fillMaxHeight()) {
            DiagTitle(tr("Приложения по размеру", "Apps by size"))
            when {
                !ui.appsLoaded -> Counting(tr("Считаю размеры приложений…", "Counting app sizes…"))
                ui.apps.isEmpty() -> DiagHint(tr("Не удалось получить список приложений.", "Could not get the list of apps."))
                else -> {
                    if (unknown) {
                        DiagHint(
                            tr(
                                "Android не сообщает размеры: дайте MCleaner «Доступ к истории использования» в «Настройках» → «Разрешения» (с Shizuku он выдаётся сам).",
                                "Android does not report sizes: give MCleaner usage access in Settings → Permissions (with Shizuku it is granted automatically).",
                            ),
                        )
                    }
                    LazyColumn(Modifier.weight(1f)) {
                        items(ui.apps, key = { it.packageName }) { r ->
                            val total = AppSpace.total(r)
                            val cache = AppSpace.cache(r)
                            val others = sharing[r.packageName] ?: 0
                            SpaceRow(
                                icon = null,
                                iconPkg = r.packageName,
                                loadIcon = vm::icon,
                                title = r.label,
                                subtitle = listOfNotNull(
                                    total?.takeIf { used > 0 }?.let { Formatters.share(it, used) + tr(" занятого места", " of used space") },
                                    cache?.takeIf { it > 0 }?.let { tr("кэш ${Formatters.size(it)}", "cache ${Formatters.size(it)}") },
                                    others.takeIf { it > 0 }?.let {
                                        tr(
                                            "место общее ещё с ${app.mcleaner.core.i18n.count(it, "приложением", "приложениями", "приложениями", "app", "apps")}",
                                            "space shared with $it more ${if (it == 1) "app" else "apps"}",
                                        )
                                    },
                                ).joinToString(" · ").ifEmpty { r.packageName },
                                sizeText = total?.let(Formatters::size) ?: "—",
                                fraction = AppSpace.share(total, used),
                                selected = r.packageName == ui.selectedApp,
                                onClick = { vm.selectApp(r.packageName) },
                            )
                        }
                    }
                }
            }
        }
        DiagCard(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState())) {
            if (selected == null) {
                AppsSummary(ui.apps, ui.uidOf, used)
            } else {
                AppDetails(selected, AppSpace.sharingUid(selected, ui.apps, ui.uidOf), used, vm)
            }
        }
    }
}

@Composable
private fun AppsSummary(apps: List<AppStorageRow>, uidOf: Map<String, Int>, used: Long) {
    DiagTitle(tr("Все приложения", "All apps"))
    val total = remember(apps, uidOf) { AppSpace.sumByUid(apps, uidOf) }
    // Never «of which» more than the whole (firmware that keeps the external cache out of the data).
    val cache = remember(apps, uidOf) { AppSpace.cacheByUid(apps, uidOf) }.coerceAtMost(total)
    if (total > 0) {
        Text(tr("Вместе: ${Formatters.bytes(total)}", "Total: ${Formatters.bytes(total)}"), fontSize = 18.sp)
        if (used > 0) {
            DiagHint(Formatters.share(total, used) + tr(" занятого места", " of used space"))
            ShareBar(AppSpace.share(total, used), Modifier.fillMaxWidth())
        }
        if (cache > 0) DiagHint(tr("Из них кэш: ${Formatters.bytes(cache)}", "Of which cache: ${Formatters.bytes(cache)}"))
    }
    DiagHint(
        tr(
            "Нажмите на приложение слева, чтобы увидеть, сколько занимают сама программа, её данные и кэш.\n\n" +
                "Здесь только просмотр. Очистить кэш — в разделе «Очистка», удалить приложение — в «Приложениях».",
            "Tap an app on the left to see how much the program, its data and its cache take.\n\n" +
                "This screen only shows. Clear cache in «Cleanup», remove an app in «Apps».",
        ),
    )
}

@Composable
private fun AppDetails(r: AppStorageRow, sharing: List<AppStorageRow>, used: Long, vm: StorageViewModel) {
    val icon by produceState<ImageBitmap?>(null, r.packageName) { value = vm.icon(r.packageName) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) {
            val bmp = icon
            if (bmp != null) Image(bmp, contentDescription = null, Modifier.size(44.dp)) else Icon(Icons.Outlined.Android, contentDescription = null)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(r.label, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(r.packageName, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
    val total = AppSpace.total(r)
    if (total == null) {
        DiagHint(tr("Android не сообщил размер этого приложения.", "Android did not report this app's size."))
        return
    }
    Text(tr("Всего: ${Formatters.size(total)}", "Total: ${Formatters.size(total)}"), fontSize = 18.sp)
    if (used > 0) DiagHint(Formatters.share(total, used) + tr(" занятого места", " of used space"))
    val s = AppSpace.split(r)
    val colors = listOf(MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.tertiary, MaterialTheme.colorScheme.error)
    SplitBar(listOf(s.program, s.data, s.cache), colors, Modifier.fillMaxWidth())
    Legend(colors[0], tr("Программа", "Program"), s.program)
    Legend(colors[1], tr("Данные (без кэша)", "Data (without cache)"), s.data)
    Legend(colors[2], tr("Кэш", "Cache"), s.cache)
    r.externalCacheBytes?.takeIf { it > 0 }?.let {
        DiagHint(tr("Кэш в общей памяти (Android/data/…/cache): ${Formatters.size(it)}", "Cache on shared storage (Android/data/…/cache): ${Formatters.size(it)}"))
    }
    if (sharing.isNotEmpty()) {
        val names = sharing.take(5).joinToString(", ") { it.label } + if (sharing.size > 5) tr(" и ещё ${sharing.size - 5}", " and ${sharing.size - 5} more") else ""
        DiagHint(
            tr(
                "Это место общее с приложениями, у которых тот же системный идентификатор (UID): $names. Android показывает его у каждого из них, а занято оно один раз.",
                "This space is shared with apps that have the same system ID (UID): $names. Android shows it for each of them, but it is taken only once.",
            ),
        )
    }
    if (r.isSystem) DiagHint(tr("Системное приложение.", "System app."))
}

@Composable
private fun Legend(color: Color, label: String, bytes: Long) {
    Row(Modifier.fillMaxWidth().heightIn(min = 32.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(14.dp).clip(CircleShape).background(color))
        Spacer(Modifier.width(10.dp))
        Text(label, Modifier.weight(1f), fontSize = 16.sp)
        Text(Formatters.size(bytes), fontSize = 16.sp)
    }
}

// ---------------------------------------------------------------- folders

@Composable
private fun FoldersView(ui: StorageUi, vm: StorageViewModel, full: Boolean) {
    val listing = ui.listing
    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        DiagCard(Modifier.weight(1.4f).fillMaxHeight()) {
            Crumbs(ui.path, vm)
            when {
                listing == null && ui.countingHere -> Counting(
                    tr(
                        "Считаю… Вся память на машине может считаться минуту-две.",
                        "Counting… The whole storage may take a minute or two in the car.",
                    ),
                )
                listing == null -> DiagHint(tr("Не удалось посчитать эту папку.", "Could not count this folder."))
                listing.folders.isEmpty() && listing.files.isEmpty() -> DiagHint(
                    when {
                        listing.viaShell && !listing.complete -> tr(
                            "Подсчёт не закончился вовремя. Попробуйте «Обновить» или откройте папку поменьше.",
                            "The count did not finish in time. Try «Refresh» or open a smaller folder.",
                        )
                        listing.unreadable > 0 || !listing.complete -> tr("Нет доступа к этой папке.", "No access to this folder.")
                        else -> tr("Папка пуста.", "The folder is empty.")
                    },
                )
                else -> FolderList(ui.path, listing, vm)
            }
        }
        DiagCard(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState())) {
            FolderSummary(ui, listing, full)
        }
    }
}

/** Up button and the path: «Память › Android › data», every part tappable. */
@Composable
private fun Crumbs(path: StoragePath, vm: StorageViewModel) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.size(MinTouch).clip(RoundedCornerShape(12.dp)).clickable(enabled = !path.isRoot, onClick = vm::up),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.AutoMirrored.Outlined.ArrowBack,
                contentDescription = tr("Наверх", "Up"),
                tint = if (path.isRoot) MaterialTheme.colorScheme.onSurface.copy(alpha = 0.3f) else MaterialTheme.colorScheme.onSurface,
            )
        }
        val scroll = rememberScrollState()
        // maxValue is known only after the new crumbs are laid out: follow it.
        LaunchedEffect(path) { snapshotFlow { scroll.maxValue }.collect { scroll.scrollTo(it) } }
        Row(Modifier.weight(1f).horizontalScroll(scroll), verticalAlignment = Alignment.CenterVertically) {
            val parts = listOf(tr("Память", "Storage")) + path.relative
            parts.forEachIndexed { i, name ->
                if (i > 0) Text("›", Modifier.padding(horizontal = 2.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                val last = i == parts.lastIndex
                Box(
                    Modifier.heightIn(min = MinTouch).clip(RoundedCornerShape(8.dp)).clickable(enabled = !last) { vm.goTo(i) }.padding(horizontal = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        name,
                        fontSize = 16.sp,
                        maxLines = 1,
                        color = if (last) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.primary,
                        style = if (last) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyLarge,
                    )
                }
            }
        }
    }
}

@Composable
private fun androidx.compose.foundation.layout.ColumnScope.FolderList(path: StoragePath, listing: FolderListing, vm: StorageViewModel) {
    val whole = listing.totalBytes ?: (listing.folders.sumOf { it.bytes } + listing.files.sumOf { it.bytes })
    val state = rememberLazyListState()
    LaunchedEffect(path) { state.scrollToItem(0) }
    LazyColumn(Modifier.weight(1f), state = state) {
        items(listing.folders, key = { "d/" + it.name }) { e -> EntryRow(e, whole) { vm.open(e.name) } }
        if (listing.files.isNotEmpty()) {
            item(key = "files") {
                DiagHint(
                    if (listing.fileCount > listing.files.size) {
                        tr("Файлы: ${listing.files.size} самых больших из ${listing.fileCount}", "Files: the ${listing.files.size} largest of ${listing.fileCount}")
                    } else {
                        tr("Файлы", "Files")
                    },
                )
            }
            items(listing.files, key = { "f/" + it.name }) { e -> EntryRow(e, whole, onClick = null) }
        }
    }
}

@Composable
private fun EntryRow(e: StorageEntry, whole: Long, onClick: (() -> Unit)?) {
    SpaceRow(
        icon = if (e.isDir) Icons.Outlined.Folder else Icons.Outlined.InsertDriveFile,
        iconPkg = null,
        loadIcon = { null },
        title = e.name,
        subtitle = if (whole > 0) Formatters.share(e.bytes, whole) else null,
        sizeText = Formatters.size(e.bytes),
        fraction = AppSpace.share(e.bytes, whole),
        selected = false,
        onClick = onClick,
    )
}

@Composable
private fun FolderSummary(ui: StorageUi, listing: FolderListing?, full: Boolean) {
    DiagTitle(if (ui.path.isRoot) tr("Общая память", "Shared storage") else ui.path.relative.last())
    DiagHint(if (ui.path.isRoot) "/sdcard" else "/sdcard/" + ui.path.relative.joinToString("/"))
    if (listing != null) {
        val total = listing.totalBytes
        if (total != null) {
            Text(Formatters.size(total), fontSize = 18.sp)
            val used = ui.volume?.usedBytes ?: 0L
            if (used > 0) {
                DiagHint(Formatters.share(total, used) + tr(" занятого места", " of used space"))
                ShareBar(AppSpace.share(total, used), Modifier.fillMaxWidth())
            }
        }
        DiagHint(
            tr(
                "Папок: ${listing.folders.size}, файлов: ${listing.fileCount}",
                "Folders: ${listing.folders.size}, files: ${listing.fileCount}",
            ),
        )
        val empty = listing.folders.isEmpty() && listing.files.isEmpty()
        if (!listing.complete && !empty) {
            DiagHint(
                if (listing.totalBytes != null) {
                    tr("Список файлов неполный: подсчёт не закончился вовремя.", "The file list is incomplete: the count did not finish in time.")
                } else {
                    tr("Подсчёт не закончился вовремя: размеры неполные.", "The count did not finish in time: sizes are incomplete.")
                },
            )
        }
        if (listing.unreadable > 0 && !empty) {
            DiagHint(tr("Не удалось прочитать папок: ${listing.unreadable} — их размер не учтён.", "Folders that could not be read: ${listing.unreadable} — not counted."))
        }
        if (!listing.viaShell) {
            DiagHint(
                tr(
                    "Без Shizuku MCleaner видит только то, к чему у него есть доступ, и считает размер по длине файлов.",
                    "Without Shizuku MCleaner sees only what it has access to and counts file lengths.",
                ),
            )
        }
    } else if (!full) {
        DiagHint(tr("С Shizuku подсчёт видит все папки.", "With Shizuku the count sees every folder."))
    }
    DiagHint(
        tr(
            "Нажмите на папку, чтобы зайти в неё. Здесь только просмотр: удалить ненужное — в разделе «Очистка».",
            "Tap a folder to open it. This screen only shows: delete what you do not need in «Cleanup».",
        ),
    )
}

// ---------------------------------------------------------------- shared pieces

@Composable
private fun Counting(text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 3.dp)
        DiagHint(text)
    }
}

/** A row with an icon, a title, a second line, the size on the right and a bar of its share under the texts. */
@Composable
private fun SpaceRow(
    icon: ImageVector?,
    iconPkg: String?,
    loadIcon: suspend (String) -> ImageBitmap?,
    title: String,
    subtitle: String?,
    sizeText: String,
    fraction: Float,
    selected: Boolean,
    onClick: (() -> Unit)?,
) {
    val appIcon by produceState<ImageBitmap?>(null, iconPkg) { value = iconPkg?.let { loadIcon(it) } }
    val bg = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(bg)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .heightIn(min = MinTouch).padding(horizontal = 4.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(36.dp), contentAlignment = Alignment.Center) {
            val bmp = appIcon
            when {
                bmp != null -> Image(bmp, contentDescription = null, Modifier.size(36.dp))
                icon != null -> Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                else -> Icon(Icons.Outlined.Android, contentDescription = null)
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle != null) Text(subtitle, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            ShareBar(fraction, Modifier.fillMaxWidth(), height = 4)
        }
        // Fixed width: every bar ends at the same place whatever the size text.
        Text(
            sizeText,
            Modifier.padding(start = 12.dp).width(76.dp),
            fontSize = 15.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.End,
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
private fun ShareBar(fraction: Float, modifier: Modifier, height: Int = 10) {
    Box(modifier.height(height.dp).clip(RoundedCornerShape(height.dp)).background(MaterialTheme.colorScheme.surfaceVariant)) {
        if (fraction > 0f) {
            Box(Modifier.fillMaxHeight().fillMaxWidth(fraction.coerceIn(0.005f, 1f)).background(MaterialTheme.colorScheme.primary))
        }
    }
}

/** One bar split into coloured parts by [parts]. */
@Composable
private fun SplitBar(parts: List<Long>, colors: List<Color>, modifier: Modifier) {
    val sum = parts.sum()
    Row(modifier.height(16.dp).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceVariant)) {
        if (sum > 0) {
            parts.forEachIndexed { i, p ->
                if (p > 0) Box(Modifier.weight(p.toFloat() / sum).fillMaxHeight().background(colors[i]))
            }
        }
    }
}
