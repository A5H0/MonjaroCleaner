package app.mcleaner.core.junk

import app.mcleaner.core.policy.BoostPolicy
import app.mcleaner.core.policy.PackageNames

/**
 * Packages Android knows for this user. [installed]: installed now (frozen ones too). [keptData]: removed,
 * but Android keeps them so they can come back — `pm uninstall -k`, or a system app taken away from the user
 * with `pm uninstall --user 0`.
 */
data class KnownPackages(val installed: Set<String>, val keptData: Set<String> = emptySet())

/**
 * Folders of apps that are gone: `<root>/Android/data|media|obb/<pkg>`. [JunkCategory.LEFTOVERS] when Android
 * no longer knows the package (SD Maid calls this CorpseFinder), [JunkCategory.KEPT_DATA] when it was removed
 * with its data kept. Kept apps (whitelist, MCleaner, Shizuku) and car apps are never offered.
 * Names are compared without case: on Android 9 the shared storage looks them up case-insensitively, so
 * `Com.Foo` is the folder of the installed `com.foo`.
 */
object Leftovers {
    /** A head unit has hundreds of packages installed; fewer means the list failed, and then nothing is offered. */
    const val MIN_INSTALLED = 50

    private val names = Regex("""^[^/]+$""")
    private val AREAS = setOf("data", "media", "obb")

    private class Lower(known: KnownPackages, keep: Set<String>) {
        val installed = known.installed.mapTo(HashSet()) { it.lowercase() }
        val kept = known.keptData.mapTo(HashSet()) { it.lowercase() }
        val protected = keep.mapTo(HashSet()) { it.lowercase() }
    }

    /** [lsOut]: full paths of the entries of the three folders, one per line. */
    fun candidates(lsOut: String, root: String, known: KnownPackages, keep: Set<String>): List<Pair<String, JunkCategory>> {
        val l = Lower(known, keep)
        return lsOut.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }
            .mapNotNull { path -> categoryOf(path, root, l)?.let { path to it } }.toList()
    }

    /** [duOut]: `du -s -k` of the candidates; one du could not size (gone, unreadable) counts as empty. */
    fun sized(duOut: String, candidates: List<Pair<String, JunkCategory>>): List<JunkItem> {
        val kb = duOut.lineSequence().mapNotNull { line ->
            val parts = line.trim().split(Regex("\\s+"), limit = 2)
            val size = parts.getOrNull(0)?.toLongOrNull() ?: return@mapNotNull null
            val path = parts.getOrNull(1) ?: return@mapNotNull null
            path to size
        }.toMap()
        return candidates.map { (path, cat) -> JunkItem(path, (kb[path] ?: 0L) * 1024, cat) }
    }

    /** At delete time: the folder is still in the state it was found in (not installed again meanwhile). */
    fun deletable(path: String, category: JunkCategory, root: String, known: KnownPackages, keep: Set<String>): Boolean =
        categoryOf(path, root, Lower(known, keep)) == category

    private fun categoryOf(path: String, root: String, l: Lower): JunkCategory? {
        if (l.installed.size < MIN_INSTALLED) return null
        val base = root.trimEnd('/') + "/Android/"
        if (!path.startsWith(base)) return null
        val rest = path.removePrefix(base)
        if (rest.substringBefore('/') !in AREAS) return null
        val name = rest.substringAfter('/', "")
        if (!names.matches(name) || !PackageNames.isValid(name)) return null
        val pkg = name.lowercase()
        if (pkg in l.installed || pkg in l.protected || BoostPolicy.isCarSystem(pkg)) return null
        return if (pkg in l.kept) JunkCategory.KEPT_DATA else JunkCategory.LEFTOVERS
    }

    /** Total size in bytes of the files under [dir]; links are not followed. */
    fun treeSize(dir: java.io.File): Long {
        var total = 0L
        val stack = ArrayDeque<java.io.File>().apply { add(dir) }
        while (stack.isNotEmpty()) {
            val f = stack.removeLast()
            if (java.nio.file.Files.isSymbolicLink(f.toPath())) continue
            if (f.isDirectory) f.listFiles()?.let { stack.addAll(it) } else total += f.length()
        }
        return total
    }

    /**
     * Deletes [dir] with everything in it. A link is removed as a link and never followed, so nothing outside
     * the folder can be touched. False if anything stayed.
     */
    fun deleteTree(dir: java.io.File): Boolean {
        val isLink = java.nio.file.Files.isSymbolicLink(dir.toPath())
        if (!isLink && dir.isDirectory) dir.listFiles()?.forEach { deleteTree(it) }
        return dir.delete() || !dir.exists()
    }
}
