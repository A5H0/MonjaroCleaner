package app.mcleaner.ui.cleanup

import app.mcleaner.core.log.L
import app.mcleaner.core.i18n.tr
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.mcleaner.AppContainer
import app.mcleaner.auto.AutoCleanWorker
import app.mcleaner.core.junk.AutoCleanFrequency
import app.mcleaner.core.junk.JunkCategory
import app.mcleaner.core.junk.JunkItem
import app.mcleaner.core.junk.JunkSelection
import app.mcleaner.core.policy.BoostPolicy
import app.mcleaner.data.Settings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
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
    val shizuku = c.shizuku.state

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
        val ok = c.cacheCleaner.trimAll()
        L.i("Cleanup", "trim all caches: $ok")
        _ui.value = _ui.value.copy(message = if (ok) tr("Кэш всех приложений очищен", "All apps' cache cleared") else tr("Не удалось очистить кэш", "Could not clear cache"))
    }

    fun dismissTrimAll() {
        _ui.value = _ui.value.copy(askTrimAll = false)
    }

    val settings: StateFlow<Settings?> = c.settings.settings.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    fun setAutoClean(frequency: AutoCleanFrequency) {
        viewModelScope.launch {
            c.settings.setAutoClean(frequency)
            c.syncBackgroundWork()
            if (frequency != AutoCleanFrequency.OFF) AutoCleanWorker.checkAfterChange(c.appContext)
        }
    }

    fun setAutoCleanSystemLogs(on: Boolean) {
        viewModelScope.launch { c.settings.setAutoCleanSystemLogs(on) }
    }

    /** Waits for an automatic cleanup to finish; that one never waits for us. */
    fun scan() = junkWork {
        val items = c.junkCleaner.scan(c.settings.current().whitelist, c.appsInUse())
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
        val removed = c.junkCleaner.delete(if (inUse == null) items.filter { app.mcleaner.core.junk.AppCacheFilter.packageOf(it.path) == null } else items, inUse.orEmpty(), c.settings.current().whitelist)
        L.i("Cleanup", "junk delete: $removed of ${items.size}")
        _ui.value = _ui.value.copy(message = tr("Удалено: $removed из ${items.size}", "Deleted: $removed of ${items.size}"))
        val rescanned = c.junkCleaner.scan(c.settings.current().whitelist, inUse).groupBy { it.category }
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
