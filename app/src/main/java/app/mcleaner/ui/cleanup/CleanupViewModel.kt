package app.mcleaner.ui.cleanup

import app.mcleaner.core.log.L
import app.mcleaner.core.i18n.tr
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.mcleaner.AppContainer
import app.mcleaner.core.junk.AutoCleanFrequency
import app.mcleaner.core.junk.ExcludedFolders
import app.mcleaner.core.junk.JunkCategory
import app.mcleaner.core.junk.JunkItem
import app.mcleaner.core.junk.JunkSelection
import app.mcleaner.core.policy.BoostPolicy
import app.mcleaner.data.Settings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock

data class CleanupUi(
    val busy: Boolean = false,
    val scanned: Boolean = false,
    val junk: Map<JunkCategory, List<JunkItem>> = emptyMap(),
    /** Selected file paths. */
    val selected: Set<String> = emptySet(),
    val askTrimAll: Boolean = false,
    /** Per-app external cache cleared before asking about the internal one. */
    val externalCleared: app.mcleaner.domain.ExternalCacheResult? = null,
    val confirmDelete: Boolean = false,
    val message: String? = null,
    /** Waiting for an automatic cleanup to finish. */
    val waitingForAuto: Boolean = false,
) {
    val selectedItems: List<JunkItem> get() = JunkSelection.selectedItems(junk, selected)
    val selectedBytes: Long get() = selectedItems.sumOf { it.sizeBytes }
}

class CleanupViewModel(private val c: AppContainer) : ViewModel() {
    private val _ui = MutableStateFlow(CleanupUi())
    val ui: StateFlow<CleanupUi> = _ui.asStateFlow()
    val access = c.access.state

    /** Folders kept out of cleanup, sorted for display. */
    val excludedFolders: StateFlow<List<String>> = c.settings.settings
        .map { it.excludedFolders.sorted() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    fun addExcludedFolder(path: String) {
        viewModelScope.launch {
            if (c.settings.addExcludedFolder(path)) {
                dropExcluded(c.settings.current().excludedFolders)
            } else {
                _ui.value = _ui.value.copy(message = tr("Не удалось добавить папку", "Could not add the folder"))
            }
        }
    }

    fun removeExcludedFolder(path: String) {
        viewModelScope.launch { c.settings.removeExcludedFolder(path) }
    }

    /** What is on screen from an earlier scan must not offer files of a folder that has just been excluded. */
    private fun dropExcluded(folders: Set<String>) {
        val u = _ui.value
        if (!u.scanned) return
        val junk = u.junk
            .mapValues { (_, items) -> items.filter { !ExcludedFolders.blocks(folders, it.path) } }
            .filterValues { it.isNotEmpty() }
        _ui.value = u.copy(junk = junk, selected = JunkSelection.retain(u.selected, junk))
    }

    /** The shared storage the folder picker starts from; the same root the scan walks. */
    fun storageRoot(): java.io.File = android.os.Environment.getExternalStorageDirectory()

    fun hasFileAccess() = c.apps.hasAllFilesAccess()

    fun clearAllCache() = work {
        val before = c.apps.totalCacheBytes()
        val apps = c.apps.loadApps(light = true)
        val whitelist = c.settings.current().whitelist
        // Same protection as Boost: apps in use (playing, navigating, accessibility, launcher, keyboard) keep their cache.
        val ctx = c.boostContext()
        val inUse = ctx.busyPackages + listOfNotNull(ctx.launcherPackage, ctx.imePackage)
        if (!ctx.busyKnown) {
            L.w("Cleanup", "clear all cache skipped: busy apps unknown")
            _ui.value = _ui.value.copy(message = tr(
                "Не удалось проверить, какие приложения сейчас заняты, — кэш не тронут, чтобы не помешать навигатору или музыке. Попробуйте ещё раз.",
                "Could not check which apps are in use — cache left alone so navigation or music is not disturbed. Please try again.",
            ))
            return@work
        }
        val targets = BoostPolicy.cacheTargets(apps, whitelist, inUse, busyKnown = ctx.busyKnown, selfPackage = ctx.selfPackage)
        val result = c.cacheCleaner.clearMany(targets, c.apps.currentUser())
        L.i("Cleanup", "clear all cache: ${targets.size} targets, cleared ${result.cleared}, per-app unsupported ${result.perPackageUnsupported}")
        if (result.perPackageUnsupported) {
            val ext = c.cacheCleaner.clearExternal(targets, android.os.Environment.getExternalStorageDirectory().path)
            _ui.value = _ui.value.copy(askTrimAll = true, externalCleared = ext)
        } else {
            val freed = (before - c.apps.totalCacheBytes()).coerceAtLeast(0)
            _ui.value = _ui.value.copy(
                message = tr("Кэш очищен: ${app.mcleaner.core.i18n.count(result.cleared, "приложение", "приложения", "приложений", "app", "apps")}", "Cache cleared: ${app.mcleaner.core.i18n.count(result.cleared, "приложение", "приложения", "приложений", "app", "apps")}") +
                    if (freed > 0) tr(", освобождено ${app.mcleaner.ui.common.Formatters.bytes(freed)}", ", freed ${app.mcleaner.ui.common.Formatters.bytes(freed)}") else "",
            )
        }
    }

    fun confirmTrimAll() = work {
        _ui.value = _ui.value.copy(askTrimAll = false)
        // The launcher's icon layout lives in its cache: copied aside, put back after (see ProtectedCache).
        val r = c.cacheCleaner.trimAll()
        L.i("Cleanup", "trim all caches: $r")
        _ui.value = _ui.value.copy(message = TrimMessage.text(r))
    }

    fun dismissTrimAll() {
        _ui.value = _ui.value.copy(askTrimAll = false)
    }

    val settings: StateFlow<Settings?> = c.settings.settings.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    fun setAutoClean(frequency: AutoCleanFrequency) {
        viewModelScope.launch { c.setAutoClean(frequency) }
    }

    fun setAutoCleanSystemLogs(on: Boolean) {
        viewModelScope.launch { c.settings.setAutoCleanSystemLogs(on) }
    }

    /** Waits for an automatic cleanup to finish; that one never waits for us. */
    fun scan() = junkWork {
        val settings = c.settings.current()
        val items = c.junkCleaner.scan(settings.whitelist, c.appsInUse(), settings.excludedFolders)
        val grouped = items.groupBy { it.category }
        L.i("Cleanup", "junk scan: " + grouped.entries.joinToString { (k, v) -> "$k ${v.size} items ${v.sumOf { it.sizeBytes }} B" })
        _ui.value = _ui.value.copy(scanned = true, junk = grouped, selected = JunkSelection.initial(grouped))
    }

    fun toggleCategory(category: JunkCategory) {
        val u = _ui.value
        _ui.value = u.copy(selected = JunkSelection.toggleCategory(u.selected, category, u.junk))
    }

    fun toggleItem(path: String) {
        val u = _ui.value
        _ui.value = u.copy(selected = JunkSelection.toggleItem(u.selected, path))
    }

    fun askDelete() {
        if (_ui.value.selectedItems.isNotEmpty()) _ui.value = _ui.value.copy(confirmDelete = true)
    }

    fun dismissDelete() {
        _ui.value = _ui.value.copy(confirmDelete = false)
    }

    fun delete() = junkWork {
        val items = _ui.value.selectedItems
        _ui.value = _ui.value.copy(confirmDelete = false)
        // Busy now (or unknown): app caches of those apps stay.
        val inUse = c.appsInUse()
        val settings = c.settings.current()
        val removed = c.junkCleaner.delete(
            if (inUse == null) items.filter { app.mcleaner.core.junk.AppCacheFilter.packageOf(it.path) == null } else items,
            inUse.orEmpty(), settings.whitelist, settings.excludedFolders,
        )
        L.i("Cleanup", "junk delete: $removed of ${items.size}")
        _ui.value = _ui.value.copy(message = tr("Удалено: $removed из ${items.size}", "Deleted: $removed of ${items.size}"))
        val rescanned = c.junkCleaner.scan(settings.whitelist, inUse, settings.excludedFolders).groupBy { it.category }
        _ui.value = _ui.value.copy(junk = rescanned, selected = JunkSelection.retain(_ui.value.selected, rescanned))
    }

    fun consumeMessage() {
        _ui.value = _ui.value.copy(message = null)
    }

    private fun junkWork(block: suspend () -> Unit) = work {
        _ui.value = _ui.value.copy(waitingForAuto = c.junkLock.isLocked)
        try {
            c.junkLock.withLock {
                _ui.value = _ui.value.copy(waitingForAuto = false)
                block()
            }
        } finally {
            _ui.value = _ui.value.copy(waitingForAuto = false)
        }
    }

    private fun work(block: suspend () -> Unit) {
        if (_ui.value.busy) return
        _ui.value = _ui.value.copy(busy = true)
        viewModelScope.launch {
            try {
                block()
            } finally {
                _ui.value = _ui.value.copy(busy = false)
            }
        }
    }
}
