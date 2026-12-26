package app.mcleaner.ui.icons

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.mcleaner.AppContainer
import app.mcleaner.core.i18n.tr
import app.mcleaner.core.launcher.IconSort
import app.mcleaner.core.launcher.IconSorter
import app.mcleaner.core.launcher.LauncherFiles
import app.mcleaner.core.launcher.LauncherRead
import app.mcleaner.core.launcher.LayoutCopy
import app.mcleaner.core.launcher.PaneGrid
import app.mcleaner.core.launcher.ShownIcons
import app.mcleaner.core.launcher.SortFacts
import app.mcleaner.core.log.L
import app.mcleaner.data.IconApp
import app.mcleaner.domain.ApplyResult
import app.mcleaner.domain.WatchState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

enum class IconsProblem { NO_ROOT, NO_LAUNCHER, FAILED }

enum class IconsBusy { LOADING, SORTING, APPLYING, SAVING, RESTORING }

data class IconsUi(
    val busy: IconsBusy? = IconsBusy.LOADING,
    val problem: IconsProblem? = null,
    val files: LauncherFiles? = null,
    /** As the user arranges it, and as the launcher has it now. */
    val grid: PaneGrid? = null,
    val launcherGrid: PaneGrid? = null,
    /** The app of each icon (by cdu file name). */
    val apps: Map<String, IconApp> = emptyMap(),
    /** Files of apps that are gone, by name, with their titles: removed by «Применить». */
    val leftovers: Map<String, String> = emptyMap(),
    /** Files of icons the launcher does not show, by name, with their titles: they take no cell. */
    val hidden: Map<String, String> = emptyMap(),
    /** Titles of more than one app: the launcher keeps one place for them. */
    val shared: List<String> = emptyList(),
    /** An icon picked by a tap, waiting for a tap on its new cell. */
    val picked: String? = null,
    val copies: Map<LayoutCopy, Long> = emptyMap(),
    val message: String? = null,
) {
    val changed: Boolean get() = grid != null && grid.slots != launcherGrid?.slots
    val canApply: Boolean
        get() = grid != null && busy == null && !grid.inventedPages &&
            (changed || leftovers.isNotEmpty() || files?.manyOldCopies == true)
}

/** «Приложения» → «Иконки лаунчера»: the order of icons in the car launcher's all-apps window. */
class IconsViewModel(private val c: AppContainer) : ViewModel() {
    private val _ui = MutableStateFlow(IconsUi())
    val ui: StateFlow<IconsUi> = _ui.asStateFlow()
    val watch = c.launcherWatch.state
    val access = c.access.state

    /** The first page stays as it is when the icons are sorted. */
    private val _keepFirstPage = MutableStateFlow(c.launcherPrefs.getBoolean(KEEP_FIRST_PAGE, false))
    val keepFirstPage: StateFlow<Boolean> = _keepFirstPage.asStateFlow()

    init {
        load()
        c.launcherWatch.resume()
        // The check of «Применить» ended: show the files as they are now (put back, or as the window keeps them).
        viewModelScope.launch {
            var last: WatchState? = null
            c.launcherWatch.state.collect { s ->
                val ended = s is WatchState.Done || s is WatchState.RolledBack
                if (ended && last != null && last != s && _ui.value.busy == null) load()
                last = s
            }
        }
    }

    fun load(message: String? = null) {
        _ui.value = _ui.value.copy(busy = IconsBusy.LOADING)
        viewModelScope.launch {
            val read = runCatching { c.launcherLayout.read() }.getOrElse { LauncherRead.Failed(it.message ?: "") }
            val copies = runCatching { c.launcherLayout.copies() }.getOrDefault(emptyMap())
            _ui.value = when (read) {
                LauncherRead.NoRoot -> IconsUi(busy = null, problem = IconsProblem.NO_ROOT, message = message)
                LauncherRead.NoLauncher -> IconsUi(busy = null, problem = IconsProblem.NO_LAUNCHER, message = message)
                is LauncherRead.Failed -> IconsUi(busy = null, problem = IconsProblem.FAILED, message = message)
                is LauncherRead.Ok -> {
                    val files = read.files
                    val apps = c.launcherApps.resolve(files.items, files.apps)
                    val leftovers = apps.filterValues { it == null }.keys.associateWith { files.items.getValue(it).title } +
                        files.broken.associateWith { it }
                    val present = files.items.filterKeys { apps[it] != null }
                    val shown = ShownIcons.find(present, files.titles, files.apps.associate { it.title to it.component }) {
                        !c.launcherApps.installed(it.substringBefore('/'))
                    }
                    val hidden = shown.hidden.associateWith { files.items.getValue(it).title }
                    val live = present - hidden.keys
                    val grid = PaneGrid.of(live, files.screenOrder)
                    L.i("Launcher", "launcher shows ${files.titles.count { it.kept > 0 }} titles; not shown: ${hidden.values}; without a file: ${shown.unknown}; of two apps: ${files.sharedTitles}")
                    L.i("Launcher", "editor: ${live.size} icons on ${grid.screens.size} pages ${grid.screens}, leftovers ${leftovers.values}, old copies ${files.oldCopies}")
                    // Saving a copy changes nothing: the order being arranged stays, unless the launcher's own changed.
                    val before = _ui.value
                    val edited = before.grid?.takeIf { before.launcherGrid == grid && before.changed }
                    IconsUi(
                        busy = null, files = files, grid = edited ?: grid, launcherGrid = grid,
                        apps = apps.filterValues { it != null }.mapValues { it.value!! },
                        leftovers = leftovers, hidden = hidden, shared = files.sharedTitles.sorted(), copies = copies, message = message,
                    )
                }
            }
        }
    }

    fun move(key: String, to: Int) {
        val g = _ui.value.grid ?: return
        _ui.value = _ui.value.copy(grid = g.move(key, to), picked = null, message = null)
    }

    /** Tap: on an icon picks it; with one picked, puts it on the cell tapped (the same icon again drops it). */
    fun tap(index: Int) {
        val u = _ui.value.copy(message = null)
        val g = u.grid ?: return
        val at = g.slots.getOrNull(index)
        val picked = u.picked
        _ui.value = when {
            picked == null -> u.copy(picked = at)
            picked == at -> u.copy(picked = null)
            else -> u.copy(grid = g.move(picked, index), picked = null)
        }
    }

    /** «Упорядочить»: only in the editor, like a move by hand. */
    fun sort(by: IconSort) {
        val u = _ui.value
        val g = u.grid ?: return
        if (u.busy != null) return
        _ui.value = u.copy(busy = IconsBusy.SORTING, picked = null)
        viewModelScope.launch {
            val scores = if (by.byUsage) c.launcherApps.scores(u.apps.mapValues { it.value.component }) else emptyMap()
            _ui.value = if (scores == null) {
                _ui.value.copy(busy = null, message = tr("Нет статистики использования: выдайте MCleaner доступ к ней («Настройки» → «Разрешения»).", "No usage stats: grant MCleaner usage access (Settings → Permissions)."))
            } else {
                val facts = u.apps.mapValues { (_, a) -> SortFacts(a.label, a.system, a.installedAt) }
                val sorted = g.arrange(_keepFirstPage.value) { IconSorter.order(by, it, facts, scores) }
                _ui.value.copy(busy = null, grid = sorted, message = IconTexts.sorted(by))
            }
        }
    }

    fun toggleKeepFirstPage() {
        val keep = !_keepFirstPage.value
        _keepFirstPage.value = keep
        c.launcherPrefs.edit().putBoolean(KEEP_FIRST_PAGE, keep).apply()
    }

    fun reset() {
        _ui.value = _ui.value.copy(grid = _ui.value.launcherGrid, picked = null)
    }

    fun apply() {
        val u = _ui.value
        val g = u.grid ?: return
        if (!u.canApply) return
        _ui.value = u.copy(busy = IconsBusy.APPLYING, picked = null)
        viewModelScope.launch {
            c.launcherWatch.pause()
            val r = runCatching { c.launcherLayout.apply(g.places(), u.leftovers.keys, ShownIcons.aside(g, u.hidden.keys)) }
                .getOrElse { L.e("Launcher", "apply failed", it); ApplyResult.NotStarted("read") }
            when (r) {
                is ApplyResult.Applied -> c.launcherWatch.start(r.layout)
                // Nothing changed: the last order is still the one to look at.
                is ApplyResult.NotStarted -> c.launcherWatch.resume()
                is ApplyResult.RolledBack -> c.launcherWatch.stop()
            }
            load(IconTexts.applied(r))
        }
    }

    fun save() = copyAction(IconsBusy.SAVING) { IconTexts.saved(c.launcherLayout.save(LayoutCopy.SAVED)) }

    fun restoreSaved() = copyAction(IconsBusy.RESTORING) {
        // A check of the last «Применить» would take the saved layout for a wrong order and undo it.
        c.launcherWatch.stop()
        IconTexts.restored(c.launcherLayout.restore(LayoutCopy.SAVED))
    }

    /** «Вернуть как было»: the copy taken before the last «Применить». */
    fun undo() = copyAction(IconsBusy.RESTORING) { IconTexts.restored(c.launcherWatch.undo()) }

    private fun copyAction(busy: IconsBusy, block: suspend () -> String) {
        if (_ui.value.busy != null) return
        _ui.value = _ui.value.copy(busy = busy)
        viewModelScope.launch {
            val text = runCatching { block() }.getOrElse { L.e("Launcher", "$busy failed", it); tr("Не удалось.", "Failed.") }
            load(text)
        }
    }

    fun consumeMessage() {
        _ui.value = _ui.value.copy(message = null)
    }

    private companion object {
        const val KEEP_FIRST_PAGE = "keep_first_page"
    }
}
