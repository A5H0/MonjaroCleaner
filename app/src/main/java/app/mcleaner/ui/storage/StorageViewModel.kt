package app.mcleaner.ui.storage

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.mcleaner.AppContainer
import app.mcleaner.core.junk.AppStorageRow
import app.mcleaner.core.log.L
import app.mcleaner.core.storage.AppSpace
import app.mcleaner.core.storage.FolderListing
import app.mcleaner.core.storage.StoragePath
import app.mcleaner.core.storage.VolumeSpace
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

enum class StorageView { APPS, FOLDERS }

data class StorageUi(
    val view: StorageView = StorageView.APPS,
    val volume: VolumeSpace? = null,
    /** Largest first (see [AppSpace.sorted]). */
    val apps: List<AppStorageRow> = emptyList(),
    val appsLoading: Boolean = false,
    val appsLoaded: Boolean = false,
    val selectedApp: String? = null,
    val path: StoragePath,
    /** Last listing of each folder opened in this session, by path. */
    val listings: Map<String, FolderListing> = emptyMap(),
    /** Folders being counted now. */
    val counting: Set<String> = emptySet(),
) {
    val listing: FolderListing? get() = listings[path.path]
    val countingHere: Boolean get() = path.path in counting
}

/** «Место»: what takes the internal storage, by app and by folder. Read-only. */
class StorageViewModel(private val c: AppContainer) : ViewModel() {
    private val _ui = MutableStateFlow(StorageUi(path = StoragePath(android.os.Environment.getExternalStorageDirectory().path)))
    val ui: StateFlow<StorageUi> = _ui.asStateFlow()
    val shizuku = c.shizuku.state

    private val scanner = app.mcleaner.domain.StorageScanner(c.shizuku)
    private val icons = ConcurrentHashMap<String, ImageBitmap>()

    /** Bumped by «Обновить» and when Shizuku comes or goes: counts started before are dropped when they finish. */
    private var generation = 0
    private var full: Boolean? = null

    fun hasUsageAccess(): Boolean = c.apps.hasUsageAccess()

    /** The screen appeared, or Shizuku came or went. */
    fun onShown(fullMode: Boolean) {
        val changed = full != null && full != fullMode
        full = fullMode
        refreshVolume()
        if (changed) {
            // With Shizuku du sees every folder and the apps get their external cache: count again.
            generation++
            _ui.value = _ui.value.copy(listings = emptyMap(), counting = emptySet())
            loadApps()
        } else if (!_ui.value.appsLoaded && !_ui.value.appsLoading) {
            loadApps()
        }
        if (_ui.value.view == StorageView.FOLDERS) ensureListing(_ui.value.path)
    }

    fun setView(view: StorageView) {
        _ui.value = _ui.value.copy(view = view)
        if (view == StorageView.FOLDERS) ensureListing(_ui.value.path)
    }

    fun selectApp(pkg: String) {
        _ui.value = _ui.value.copy(selectedApp = pkg)
    }

    fun open(name: String) = go(_ui.value.path.child(name))
    fun up() = go(_ui.value.path.up())
    fun goTo(level: Int) = go(_ui.value.path.upTo(level))

    private fun go(path: StoragePath) {
        _ui.value = _ui.value.copy(path = path)
        ensureListing(path)
    }

    /** «Обновить»: the free space, and what the current view shows, counted anew. */
    fun refresh() {
        refreshVolume()
        if (_ui.value.view == StorageView.APPS) {
            loadApps()
        } else {
            if (_ui.value.countingHere) return
            generation++
            _ui.value = _ui.value.copy(listings = emptyMap(), counting = emptySet())
            ensureListing(_ui.value.path)
        }
    }

    private fun ensureListing(path: StoragePath) {
        val key = path.path
        val st = _ui.value
        if (key in st.listings || key in st.counting) return
        val gen = generation
        _ui.value = st.copy(counting = st.counting + key)
        viewModelScope.launch {
            val t0 = android.os.SystemClock.elapsedRealtime()
            val listing = runCatching { scanner.list(key) }
                .onFailure { L.w("Storage", "count failed", it) }
                .getOrNull()
            if (gen != generation) return@launch
            val now = _ui.value
            _ui.value = now.copy(
                counting = now.counting - key,
                listings = if (listing != null) now.listings + (key to listing) else now.listings,
            )
            if (listing != null) {
                L.i(
                    "Storage",
                    "counted ${if (path.isRoot) "/sdcard" else "a folder ${path.relative.size} deep"} in ${android.os.SystemClock.elapsedRealtime() - t0} ms: " +
                        "${listing.folders.size} folders, ${listing.fileCount} files, complete ${listing.complete}, unreadable ${listing.unreadable}, shell ${listing.viaShell}",
                )
            }
        }
    }

    private fun loadApps() {
        if (_ui.value.appsLoading) return
        _ui.value = _ui.value.copy(appsLoading = true)
        viewModelScope.launch {
            val rows = runCatching { c.apps.storageRows() }.onFailure { L.w("Storage", "app sizes failed", it) }.getOrNull()
            _ui.value = _ui.value.copy(
                apps = rows?.let(AppSpace::sorted) ?: _ui.value.apps,
                appsLoading = false,
                appsLoaded = true,
            )
        }
    }

    private fun refreshVolume() {
        viewModelScope.launch {
            val v = withContext(Dispatchers.IO) {
                runCatching {
                    val fs = android.os.StatFs(android.os.Environment.getDataDirectory().path)
                    VolumeSpace(totalBytes = fs.totalBytes, freeBytes = fs.availableBytes)
                }.getOrNull()
            }
            if (v != null) _ui.value = _ui.value.copy(volume = v)
        }
    }

    suspend fun icon(pkg: String): ImageBitmap? = icons[pkg] ?: withContext(Dispatchers.IO) {
        runCatching { c.appContext.packageManager.getApplicationIcon(pkg).toBitmap(96, 96).asImageBitmap() }
            .getOrNull()?.also { icons[pkg] = it }
    }
}
