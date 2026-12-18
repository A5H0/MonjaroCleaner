package app.mcleaner.core.junk

import java.io.File
import java.util.Locale

/**
 * Folders the user keeps out of file cleanup: nothing inside is offered or deleted, and a folder that holds
 * one of them is never removed as a whole. Paths are compared whole segment by segment (`/a/b` does not cover
 * `/a/bc`) and without regard to case, because the shared storage of a phone or head unit is case-insensitive.
 */
object ExcludedFolders {
    /** More than anyone needs; bounds what a foreign settings file can push into the settings. */
    const val MAX = 100

    private const val MAX_LENGTH = 1024

    /** An absolute path without trailing slash, or null when [path] is not a usable folder path. */
    fun normalize(path: String): String? {
        val p = path.trim().trimEnd('/')
        if (p.length < 2 || p.length > MAX_LENGTH || !p.startsWith("/")) return null
        if (p.any { it == '\u0000' || it == '\n' || it == '\r' }) return null
        val parts = p.substring(1).split('/')
        if (parts.any { it.isEmpty() || it == "." || it == ".." }) return null
        return p
    }

    /** [path] is [folder] itself or lies inside it. */
    fun covers(folder: String, path: String): Boolean {
        val f = folder.lowercase(Locale.ROOT)
        val p = path.lowercase(Locale.ROOT)
        return p == f || p.startsWith("$f/")
    }

    fun isCovered(folders: Set<String>, path: String): Boolean = folders.any { covers(it, path) }

    /**
     * Deleting [path] would touch an excluded folder: it lies inside one, or it is a folder that holds one
     * (a leftover app folder with an excluded subfolder is not removed as a whole).
     */
    fun blocks(folders: Set<String>, path: String): Boolean = folders.any { covers(it, path) || covers(path, it) }

    /**
     * The folders as written plus where they really lead: `/sdcard` and `/storage/emulated/0` are one place,
     * and a symlink must not be a way around an exclusion.
     */
    fun withRealPaths(folders: Set<String>): Set<String> {
        if (folders.isEmpty()) return folders
        val out = LinkedHashSet(folders)
        for (f in folders) {
            val real = try {
                File(f).canonicalPath
            } catch (_: java.io.IOException) {
                null
            }
            if (real != null && real != "/") out += real
        }
        return out
    }
}
