package app.mcleaner.domain

import app.mcleaner.core.junk.ProtectedCache
import app.mcleaner.core.log.L
import app.mcleaner.core.policy.PackageNames
import app.mcleaner.privileged.Privileged
import app.mcleaner.privileged.shellQuote

data class CacheResult(val cleared: Int, val failed: List<String>, val perPackageUnsupported: Boolean)

data class ExternalCacheResult(val apps: Int, val bytes: Long)

/** The internal cache (`/data/user/<userId>/<pkg>/cache`, `code_cache`, the same in `user_de`) of an app cleared file by file. */
enum class InternalCache {
    CLEARED,

    /** Some files would not go. */
    PARTLY,

    /** Only root may reach another app's private folders. */
    NO_ROOT,
}

/** [freedBytes]: both caches together; [kept]: files left on purpose, see [ProtectedCache]. */
data class KeepingResult(val internal: InternalCache, val freedBytes: Long, val kept: Int)

/** [externalRoot]: the shared storage, `/storage/emulated/0`; used for the apps in [ProtectedCache]. */
class CacheCleaner(private val privileged: Privileged, private val externalRoot: () -> String = { DEFAULT_ROOT }) {
    /** Apps in [ProtectedCache] never go through deleteCache: on Android 9 it also empties their external cache. */
    suspend fun clearOne(pkg: String, userId: Int): Boolean =
        if (ProtectedCache.covers(pkg)) clearKeeping(pkg, userId)?.internal == InternalCache.CLEARED
        else privileged.deleteCache(pkg, userId)

    /** Per-package clear. Three refusals in a row before any success means the platform doesn't allow it. */
    suspend fun clearMany(pkgs: List<String>, userId: Int): CacheResult {
        var cleared = 0
        val failed = mutableListOf<String>()
        for ((i, pkg) in pkgs.withIndex()) {
            if (clearOne(pkg, userId)) {
                cleared++
            } else {
                failed += pkg
                if (cleared == 0 && failed.size >= GIVE_UP_AFTER) {
                    return CacheResult(0, failed + pkgs.drop(i + 1), perPackageUnsupported = true)
                }
            }
        }
        return CacheResult(cleared, failed, perPackageUnsupported = false)
    }

    /**
     * Clears an app's cache as the system would, but file by file, leaving the files [ProtectedCache] lists for
     * it. The internal cache needs root; without root only the external cache is cleared. Null: nothing was done.
     */
    suspend fun clearKeeping(pkg: String, userId: Int, root: String = externalRoot()): KeepingResult? {
        if (!privileged.isAvailable || !PackageNames.isValid(pkg) || userId < 0) return null
        val keep = ProtectedCache.patternsFor(pkg)
        val r = privileged.exec(keepingCommand(pkg, userId, root, keep))
        val values = r.out.lines().mapNotNull { line ->
            line.trim().split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1].trim() }
        }.toMap()
        val internal = when (values["internal"]) {
            "ok" -> InternalCache.CLEARED
            "partly" -> InternalCache.PARTLY
            "denied" -> InternalCache.NO_ROOT
            else -> null
        }
        if (!r.ok || internal == null) {
            L.w("Cache", "clear $pkg keeping $keep: failed, exit ${r.code}: ${r.out.take(200)}")
            return null
        }
        val freedKb = (values["freed_kb"]?.toLongOrNull() ?: 0).coerceAtLeast(0)
        return KeepingResult(internal, freedKb * 1024, kept = values["kept"]?.toIntOrNull() ?: 0)
            .also { L.i("Cache", "clear $pkg keeping $keep: $it") }
    }

    /**
     * The part of the cache Android still lets us clear per app without system privileges:
     * `<root>/Android/data/<pkg>/cache`. The internal cache (/data/data/<pkg>/cache) needs
     * INTERNAL_DELETE_CACHE_FILES, which only firmware-signed apps have. The files [ProtectedCache] lists stay.
     */
    suspend fun clearExternal(pkgs: List<String>, root: String): ExternalCacheResult {
        if (pkgs.isEmpty() || !privileged.isAvailable) return ExternalCacheResult(0, 0)
        val dirs = pkgs.map { "$root/Android/data/$it/cache" }
        // Missing folders make du and the cleanup «fail»; that is expected, so the exit code is not a warning.
        val du = privileged.exec("du -sk ${dirs.joinToString(" ") { shellQuote(it) }} 2>/dev/null; true").out
        val sizesKb = du.lines().mapNotNull { it.trim().split(Regex("\\s+"), limit = 2).firstOrNull()?.toLongOrNull() }
            .map { (it - EMPTY_DIR_KB).coerceAtLeast(0) }
        privileged.exec(
            pkgs.zip(dirs).joinToString("; ") { (pkg, d) ->
                val keep = ProtectedCache.patternsFor(pkg)
                if (keep.isEmpty()) "[ -d ${shellQuote(d)} ] && find ${shellQuote(d)} -mindepth 1 -delete"
                else "[ -d ${shellQuote(d)} ] && { ${emptyKeeping(shellQuote(d), keep)}; }"
            } + "; true",
        )
        return ExternalCacheResult(apps = sizesKb.count { it > 0 }, bytes = sizesKb.sum() * 1024)
    }

    /**
     * Clears every app's cache, including navigation. Only on explicit user confirmation. The system's own
     * clearing: it spares nothing, not even the files in [ProtectedCache].
     */
    suspend fun trimAll(): Boolean = privileged.exec("pm trim-caches 999G").ok

    companion object {
        private const val GIVE_UP_AFTER = 3
        private const val EMPTY_DIR_KB = 4L
        private const val DEFAULT_ROOT = "/storage/emulated/0"

        /**
         * Empties the folder [dir] (already quoted) but for the files named like [keep]: the files first, then the
         * folders that are empty now. rmdir leaves a folder that still holds a kept file.
         */
        private fun emptyKeeping(dir: String, keep: List<String>): String =
            "find $dir -mindepth 1 ! -type d ${keep.joinToString(" ") { "! -name ${shellQuote(it)}" }} -delete; " +
                "find $dir -mindepth 1 -depth -type d -exec rmdir {} \\; 2>/dev/null"

        /**
         * One script: as root, empty the internal cache and code cache (CE and DE storage); empty the external
         * cache but for [keep]. Prints `internal=ok|partly|denied`, `freed_kb=N` (both caches) and `kept=N`.
         */
        fun keepingCommand(pkg: String, userId: Int, root: String, keep: List<String>): String {
            val internal = listOf("user", "user_de")
                .flatMap { base -> listOf("cache", "code_cache").map { "/data/$base/$userId/$pkg/$it" } }
                .joinToString(" ") { shellQuote(it) }
            val ext = shellQuote("$root/Android/data/$pkg/cache")
            val kept = keep.joinToString(" -o ") { "-name ${shellQuote(it)}" }
            return listOf(
                // The size of the folders given, in KB; missing ones count 0.
                "s() { t=0; for d in \"\$@\"; do if [ -d \"\$d\" ]; then k=\$(du -sk \"\$d\" 2>/dev/null | cut -f1); t=\$((t + \${k:-0})); fi; done; echo \$t; }",
                "if [ \"\$(id -u)\" = 0 ]; then set -- $internal; else set --; fi",
                "b=\$(s \"\$@\" $ext)",
                "if [ \$# -gt 0 ]; then r=ok; for d in \"\$@\"; do if [ -d \"\$d\" ]; then find \"\$d\" -mindepth 1 -delete 2>/dev/null || r=partly; fi; done; else r=denied; fi",
                "if [ -d $ext ]; then ${emptyKeeping(ext, keep)}; fi",
                "echo internal=\$r",
                "echo freed_kb=\$((b - \$(s \"\$@\" $ext)))",
                if (keep.isEmpty()) "echo kept=0"
                else "if [ -d $ext ]; then echo kept=\$(find $ext ! -type d \\( $kept \\) | wc -l); else echo kept=0; fi",
            ).joinToString("\n")
        }
    }
}
