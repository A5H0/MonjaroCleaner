package app.mcleaner.domain

import android.os.Environment
import app.mcleaner.core.i18n.tr
import app.mcleaner.core.junk.AppCacheFilter
import app.mcleaner.core.junk.AutoJunk
import app.mcleaner.core.junk.ExcludedFolders
import app.mcleaner.core.junk.JunkCategory
import app.mcleaner.core.junk.JunkItem
import app.mcleaner.core.junk.JunkScanner
import app.mcleaner.core.junk.KnownPackages
import app.mcleaner.core.junk.Leftovers
import app.mcleaner.core.junk.SystemLogJunk
import app.mcleaner.privileged.Privileged
import app.mcleaner.privileged.shellQuote
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File

class JunkCleaner(
    private val privileged: Privileged,
    private val scanner: JunkScanner,
    private val root: () -> File = { Environment.getExternalStorageDirectory() },
    private val selfPackage: String? = null,
    /** Every installed package, frozen and removed-with-data ones too; empty turns the leftovers search off. */
    private val installedPackages: suspend () -> KnownPackages = { KnownPackages(emptySet()) },
    private val now: () -> Long = System::currentTimeMillis,
    /** For [scanAuto]: only what nobody touched for a day. */
    private val autoScanner: JunkScanner = autoScanner(now),
    /** Where [scanAuto] walks the storage: a low-priority thread in the app. */
    private val autoDispatcher: CoroutineDispatcher = Dispatchers.IO,
    /** Names inside a folder, or null when the app cannot read it (`Android/data` on Android 11+). */
    private val listDir: (File) -> List<String>? = { it.list()?.toList() },
) {
    /** MCleaner and Shizuku keep their own files and cache, whatever the user picks. */
    private val own = setOfNotNull(selfPackage, app.mcleaner.core.policy.BoostPolicy.SHIZUKU_PACKAGE) + app.mcleaner.core.policy.BoostPolicy.ROOT_MANAGERS


    /**
     * [whitelist]: nothing under `Android/data|media/<pkg>` of whitelisted and car packages is offered
     * (offline maps, tracks, settings), neither found files nor app caches.
     */
    /**
     * [inUse]: apps in use now (playing, navigating…) keep their files and cache; null when that is unknown,
     * and then no app's cache folder is offered.
     *
     * [excluded]: folders kept out of cleanup. Nothing inside them is offered, and a folder that holds one is not
     * offered as a whole.
     */
    suspend fun scan(
        whitelist: Set<String>,
        inUse: Set<String>? = emptySet(),
        excluded: Set<String> = emptySet(),
    ): List<JunkItem> = withContext(Dispatchers.IO) {
        val root = root()
        val keep = whitelist + inUse.orEmpty() + own
        val skip = ExcludedFolders.withRealPaths(excluded)
        val found = scanner.scan(root) { AppCacheFilter.protectedOwner(it.path, keep) || ExcludedFolders.isCovered(skip, it.path) }
            .filterTo(mutableListOf()) { !AppCacheFilter.protectedOwner(it.path, keep) && !ExcludedFolders.blocks(skip, it.path) }
        if (privileged.isAvailable && inUse != null) {
            val seen = found.mapTo(HashSet()) { it.path }
            // An empty cache dir is already listed as an empty folder: list each path once.
            found += appDataCaches(root).filter {
                AppCacheFilter.allowed(it.path, keep) && it.path !in seen && !ExcludedFolders.blocks(skip, it.path)
            }
        }
        // Without Shizuku too: where the app can read Android/data itself (Android 9, 10) it needs no shell.
        val left = leftovers(root, keep - (whitelist - inUse.orEmpty() - own), whitelist, skip)
        // A removed app's folder goes as a whole: drop what was found inside it.
        if (left.isNotEmpty()) found.removeAll { f -> left.any { f.path.startsWith(it.path + "/") } }
        found += left
        if (privileged.isAvailable) {
            // Not a failure of the whole scan: the rest is still worth showing.
            found += systemLogs().orEmpty()
        }
        found
    }

    /**
     * For the automatic cleanup: only what [AutoJunk] allows. No whole folders (caches, leftovers), so no `du` over
     * the apps. [inUse] null (unknown): nothing of any app. Throws when the storage or the logs cannot be read.
     */
    suspend fun scanAuto(
        whitelist: Set<String>, inUse: Set<String>?, systemLogs: Boolean, excluded: Set<String> = emptySet(),
    ): List<JunkItem> = withContext(autoDispatcher) {
        val root = root()
        checkNotNull(root.listFiles()) { tr("нет доступа к памяти", "no access to storage") }
        val keep = whitelist + inUse.orEmpty() + own
        val skip = ExcludedFolders.withRealPaths(excluded)
        val job = coroutineContext
        val found = autoScanner.scan(root) { dir ->
            job.ensureActive()
            AppCacheFilter.protectedOwner(dir.path, keep) || (inUse == null && AppCacheFilter.ownerOf(dir.path) != null) ||
                ExcludedFolders.isCovered(skip, dir.path)
        }
        val logs = if (systemLogs) checkNotNull(systemLogs()) { tr("не удалось прочитать логи системы", "could not read the system logs") } else emptyList()
        (found + logs).filter { AutoJunk.allowed(it, root.path, keep, systemLogs) && !ExcludedFolders.blocks(skip, it.path) }
    }

    /** Old system logs and captures; null when they could not be listed. */
    private suspend fun systemLogs(): List<JunkItem>? {
        val r = privileged.exec(SystemLogJunk.LIST_COMMAND)
        return if (r.ok) SystemLogJunk.parse(r.out, now()) else null
    }

    /**
     * Returns how many items were removed. Each kind gets the narrowest command that does the job:
     * empty folders `rmdir` (fails unless empty), files `rm -f`; only an app's `Android/data/<pkg>/cache`
     * folder is removed recursively. `Android/data` is hidden from apps on Android 11, so it goes via shell.
     */
    suspend fun delete(
        items: List<JunkItem>,
        inUse: Set<String> = emptySet(),
        whitelist: Set<String> = emptySet(),
        excluded: Set<String> = emptySet(),
    ): Int = deleteItems(items, inUse, whitelist, excluded).size

    /** The same, returning what was removed; [onRemoved] hears of it at once, in case the work is cut short. */
    suspend fun deleteItems(
        requested: List<JunkItem>, inUse: Set<String>, whitelist: Set<String>,
        excluded: Set<String> = emptySet(), onRemoved: (List<JunkItem>) -> Unit = {},
    ): List<JunkItem> = withContext(Dispatchers.IO) {
        // 2026-12-06 a cleanup took the car launcher's cache and its icon layout: such files never go, whatever the list says.
        // Excluded folders are re-checked here: the list may be older than the user's last change to them.
        val skip = ExcludedFolders.withRealPaths(excluded)
        val items = requested.filter { (it.category in FOLDER_GROUPS || !AppCacheFilter.neverDeleted(it.path)) && !ExcludedFolders.blocks(skip, it.path) }
        val (system, others) = items.partition { it.category in SYSTEM_GROUPS }
        val installed = if (others.any { it.category in FOLDER_GROUPS }) safeInstalled() else KnownPackages(emptySet())
        val rootPath = root().path
        // Files in Android/data go through the shell: many at once, a process for each would take minutes.
        val (shellFiles, rest) = others.partition { viaShell(it.path) && isPlainFile(it) }
        val removed = mutableListOf<JunkItem>()
        fun gone(part: List<JunkItem>) {
            removed += part
            if (part.isNotEmpty()) onRemoved(part)
        }
        rest.forEach {
            ensureActive()
            if (deleteOne(it, inUse + own, whitelist, installed, rootPath, skip)) gone(listOf(it))
        }
        deleteFiles(shellFiles, ::gone)
        if (system.isNotEmpty() && privileged.isAvailable) {
            // Listed again first: the system reuses names (tombstone_00…), so an old file may be a fresh one by now.
            val still = systemLogs().orEmpty().mapTo(HashSet()) { it.path }
            deleteFiles(system.filter { it.path in still }, ::gone)
        }
        removed
    }

    private fun viaShell(path: String) = "/Android/data/" in path && privileged.isAvailable

    private fun isPlainFile(item: JunkItem) =
        item.category !in FOLDER_GROUPS && item.category != JunkCategory.EMPTY_DIRS && AppCacheFilter.packageOf(item.path) == null

    private suspend fun deleteFiles(items: List<JunkItem>, gone: (List<JunkItem>) -> Unit) {
        items.chunked(FILES_AT_ONCE).forEach { part ->
            currentCoroutineContext().ensureActive()
            // The shell finishes a batch it has begun, whatever happens to us: hear it out, so it gets counted.
            withContext(NonCancellable) {
                val out = privileged.execLong(deleteFilesCommand(part.map { it.path }), FILES_TIMEOUT_MS).out.lines().toSet()
                gone(part.filter { it.path in out })
            }
        }
    }

    private suspend fun deleteOne(
        item: JunkItem,
        inUse: Set<String>,
        whitelist: Set<String>,
        installed: KnownPackages,
        rootPath: String,
        excluded: Set<String>,
    ): Boolean {
        val path = item.path
        // Re-checked here: the list on screen may be older than the user's last change to the excluded folders.
        if (ExcludedFolders.blocks(excluded, path)) return false
        if (item.category in FOLDER_GROUPS) {
            // Re-checked here: the app may have been installed again since the scan. A big obb takes a while;
            // a folder that is already gone does not count as removed.
            if (!Leftovers.deletable(path, item.category, rootPath, installed, if (item.whitelisted) inUse else inUse + whitelist)) return false
            // The app's own file access first (Android 9, 10); the shell only for what the app cannot remove itself.
            val dir = File(path)
            if (dir.exists() && Leftovers.deleteTree(dir) && !dir.exists()) return true
            val q = shellQuote(path)
            return privileged.isAvailable && privileged.execLong("[ -d $q ] && rm -rf $q", LEFTOVER_DELETE_TIMEOUT_MS).ok
        }
        val file = File(path)
        if (item.category == JunkCategory.EMPTY_DIRS) {
            return if (viaShell(path)) {
                privileged.exec("rmdir ${shellQuote(path)}").ok
            } else {
                file.isDirectory && file.listFiles()?.isEmpty() == true && file.delete()
            }
        }
        if (AppCacheFilter.packageOf(path) != null) {
            // Re-checked here: a recursive delete only ever hits a real app's cache folder, of an app not in use now.
            return privileged.isAvailable && AppCacheFilter.allowed(path, inUse) &&
                privileged.exec("rm -rf ${shellQuote(path)}").ok
        }
        return file.isFile && file.delete()
    }

    /** A package manager that throws means «unknown»: no leftovers are offered or deleted. */
    private suspend fun safeInstalled(): KnownPackages = try {
        installedPackages()
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        app.mcleaner.core.log.L.w("Cleanup", "installed packages unavailable: ${e.message}")
        KnownPackages(emptySet())
    }

    /**
     * Folders of removed apps in `Android/data|media|obb`. The app lists and measures what it can read itself;
     * what is hidden from it (Android 11+) goes via shell. Listed first and only the candidates sized: `du` over
     * every app's folder (offline maps) is slow. Shell output cut by a timeout or the size limit is not trusted.
     */
    private suspend fun leftovers(root: File, keep: Set<String>, whitelist: Set<String>, excluded: Set<String>): List<JunkItem> {
        val installed = safeInstalled()
        if (installed.installed.size < Leftovers.MIN_INSTALLED) return emptyList()
        val paths = StringBuilder()
        val hiddenAreas = ArrayList<File>()
        for (area in listOf("data", "media", "obb")) {
            val base = File(root, "Android/$area")
            val names = listDir(base)
            if (names == null) hiddenAreas += base else names.forEach { paths.append(File(base, it).path).append('\n') }
        }
        if (hiddenAreas.isNotEmpty() && privileged.isAvailable) {
            val ls = privileged.exec("ls -1d ${hiddenAreas.joinToString(" ") { "${shellQuote(it.path)}/*" }} 2>/dev/null; true")
            if (!ls.ok) return emptyList()
            paths.append(ls.out)
        }
        val candidates = Leftovers.candidates(paths.toString(), root.path, installed, keep)
            .filter { !ExcludedFolders.blocks(excluded, it.first) }
        app.mcleaner.core.log.L.i(
            "Cleanup",
            "leftovers: ${installed.installed.size} installed, kept data ${installed.keptData.sorted()}, found ${candidates.size}",
        )
        if (candidates.isEmpty()) return emptyList()
        val (readable, hidden) = candidates.partition { listDir(File(it.first)) != null }
        val du = StringBuilder()
        readable.forEach { du.append((Leftovers.treeSize(File(it.first)) + 1023) / 1024).append('\t').append(it.first).append('\n') }
        if (hidden.isNotEmpty() && privileged.isAvailable) {
            val r = privileged.exec("du -s -k ${hidden.joinToString(" ") { shellQuote(it.first) }} 2>/dev/null; true")
            if (!r.ok) return emptyList()
            du.append(r.out)
        }
        // Whitelisted apps' folders are shown (with a note), never picked automatically.
        val listed = whitelist.mapTo(HashSet()) { it.lowercase() }
        return Leftovers.sized(du.toString(), candidates).map { it.copy(whitelisted = File(it.path).name.lowercase() in listed) }
    }

    /** `Android/data/<pkg>/cache` dirs are hidden from apps on Android 11, but visible to shell. */
    private suspend fun appDataCaches(root: File): List<JunkItem> {
        val base = File(root, "Android/data").path
        val r = privileged.exec("du -s -k ${shellQuote(base)}/*/cache 2>/dev/null")
        return r.out.lines().mapNotNull { line ->
            val parts = line.trim().split(Regex("\\s+"), limit = 2)
            val kb = parts.getOrNull(0)?.toLongOrNull() ?: return@mapNotNull null
            val path = parts.getOrNull(1) ?: return@mapNotNull null
            if (kb <= 0) null else JunkItem(path, kb * 1024, JunkCategory.TEMP)
        }
    }

    companion object {
        /** Only what nobody touched for a day; not what is dated before the clock was set: it may be of this drive. */
        fun autoScanner(now: () -> Long) =
            JunkScanner(now = now, minAgeMs = 24 * 3_600_000L, notBeforeMs = app.mcleaner.core.junk.AutoCleanSchedule.CLOCK_SET_MS)

        /** Files only, by full path; prints each path that is really gone. */
        fun deleteFilesCommand(paths: List<String>): String =
            "for f in ${paths.joinToString(" ") { shellQuote(it) }}; do rm -f \"\$f\" 2>/dev/null; [ -e \"\$f\" ] || echo \"\$f\"; done; true"

        private const val FILES_AT_ONCE = 100
        private const val FILES_TIMEOUT_MS = 2 * 60_000L
        private val SYSTEM_GROUPS = setOf(JunkCategory.SYSTEM_LOGS, JunkCategory.NET_CAPTURES)

        /** Removing a game's obb or an old navigator's maps (gigabytes) can take minutes on the head unit. */
        private const val LEFTOVER_DELETE_TIMEOUT_MS = 5 * 60_000L

        /** Whole app folders, removed recursively. */
        private val FOLDER_GROUPS = setOf(JunkCategory.LEFTOVERS, JunkCategory.KEPT_DATA)
    }
}
