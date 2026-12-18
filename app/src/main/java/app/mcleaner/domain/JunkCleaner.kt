package app.mcleaner.domain

import android.os.Environment
import app.mcleaner.core.junk.AppCacheFilter
import app.mcleaner.core.junk.ExcludedFolders
import app.mcleaner.core.junk.JunkCategory
import app.mcleaner.core.junk.JunkItem
import app.mcleaner.core.junk.JunkScanner
import app.mcleaner.core.junk.KnownPackages
import app.mcleaner.core.junk.Leftovers
import app.mcleaner.privileged.Privileged
import app.mcleaner.privileged.shellQuote
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

class JunkCleaner(
    private val privileged: Privileged,
    private val scanner: JunkScanner,
    private val root: () -> File = { Environment.getExternalStorageDirectory() },
    private val selfPackage: String? = null,
    /** Every installed package, frozen and removed-with-data ones too; empty turns the leftovers search off. */
    private val installedPackages: suspend () -> KnownPackages = { KnownPackages(emptySet()) },
    /** Names inside a folder, or null when the app cannot read it (`Android/data` on Android 11+). */
    private val listDir: (File) -> List<String>? = { it.list()?.toList() },
) {
    /** MCleaner and Shizuku keep their own files and cache, whatever the user picks. */
    private val own = setOfNotNull(selfPackage, app.mcleaner.core.policy.BoostPolicy.SHIZUKU_PACKAGE)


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
        val found = scanner.scan(root).filterTo(mutableListOf()) {
            !AppCacheFilter.protectedOwner(it.path, keep) && !ExcludedFolders.blocks(skip, it.path)
        }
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
        found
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
    ): Int = withContext(Dispatchers.IO) {
        val installed = if (items.any { it.category in FOLDER_GROUPS }) safeInstalled() else KnownPackages(emptySet())
        val rootPath = root().path
        val skip = ExcludedFolders.withRealPaths(excluded)
        items.count { deleteOne(it, inUse + own, whitelist, installed, rootPath, skip) }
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
        val viaShell = "/Android/data/" in path && privileged.isAvailable
        if (item.category == JunkCategory.EMPTY_DIRS) {
            return if (viaShell) {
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
        return if (viaShell) privileged.exec("rm -f ${shellQuote(path)}").ok else file.isFile && file.delete()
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

    private companion object {
        /** Removing a game's obb or an old navigator's maps (gigabytes) can take minutes on the head unit. */
        const val LEFTOVER_DELETE_TIMEOUT_MS = 5 * 60_000L

        /** Whole app folders, removed recursively. */
        val FOLDER_GROUPS = setOf(JunkCategory.LEFTOVERS, JunkCategory.KEPT_DATA)
    }
}
