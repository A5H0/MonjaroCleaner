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
import app.mcleaner.core.storage.FolderCounts
import app.mcleaner.core.storage.FolderListing
import app.mcleaner.core.storage.StoragePath
import app.mcleaner.core.storage.VolumeSpace
import kotlinx.coroutines.CancellationException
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
    /** Apps whose APK lies on /data: only their program takes the internal storage (see [AppSpace.onData]). */
    val codeOnData: Set<String> = emptySet(),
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
    private val counts = FolderCounts()
    private var full: Boolean? = null

    /** Shizuku came or went while the apps were loading: load them again when done (external cache). */
    private var appsStale = false

    /** The screen appeared, or Shizuku came or went. */
    fun onShown(fullMode: Boolean) {
        val changed = full != null && full != fullMode
        full = fullMode
        refreshVolume()
        if (changed) {
            // With Shizuku du sees every folder and the apps get their external cache: count again.
            counts.invalidate()
            publishCounts()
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
            counts.invalidate(keepRunning = true)
            publishCounts()
            ensureListing(_ui.value.path)
        }
    }

    private fun publishCounts() {
        _ui.value = _ui.value.copy(listings = counts.listings, counting = counts.counting)
    }

    private fun ensureListing(path: StoragePath) {
        val key = path.path
        val token = counts.begin(key) ?: return
        publishCounts()
        viewModelScope.launch {
            val t0 = android.os.SystemClock.elapsedRealtime()
            val listing = try {
                scanner.list(key)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                L.w("Storage", "count failed", e)
                null
            }
            val stored = counts.finish(key, token, listing)
            publishCounts()
            if (listing != null) {
                L.i(
                    "Storage",
                    "counted ${if (path.isRoot) "/sdcard" else "a folder ${path.relative.size} deep"} in ${android.os.SystemClock.elapsedRealtime() - t0} ms: " +
                        "${listing.folders.size} folders, ${listing.fileCount} files, complete ${listing.complete}, unreadable ${listing.unreadable}, " +
                        "shell ${listing.viaShell}, kept $stored",
                )
            }
            // Started before «Обновить» or a Shizuku change: if the folder is still on screen, count it anew.
            val st = _ui.value
            if (!stored && listing != null && st.view == StorageView.FOLDERS && st.path.path == key) ensureListing(st.path)
        }
    }

    private fun loadApps() {
        if (_ui.value.appsLoading) {
            appsStale = true
            return
        }
        appsStale = false
        _ui.value = _ui.value.copy(appsLoading = true)
        viewModelScope.launch {
            val onData = withContext(Dispatchers.IO) {
                runCatching {
                    @Suppress("DEPRECATION")
                    c.appContext.packageManager.getInstalledApplications(android.content.pm.PackageManager.MATCH_DISABLED_COMPONENTS)
                        .filter { it.sourceDir?.startsWith("/data/") == true }
                        .mapTo(HashSet()) { it.packageName }
                }.getOrDefault(emptySet())
            }
            val rows = try {
                c.apps.storageRows()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                L.w("Storage", "app sizes failed", e)
                null
            }
            _ui.value = _ui.value.copy(
                apps = rows?.let(AppSpace::sorted) ?: _ui.value.apps,
                codeOnData = if (rows != null) onData else _ui.value.codeOnData,
                appsLoading = false,
                appsLoaded = true,
            )
            if (appsStale) loadApps()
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
