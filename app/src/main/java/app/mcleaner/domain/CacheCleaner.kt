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

/** What became of an app's kept files (see [ProtectedCache]) around the system's whole-cache clear. */
enum class Kept {
    /** The app had none of them. */
    NOTHING,

    /** The cleaning did not take them. */
    UNTOUCHED,
    RESTORED,

    /** The copies stay in [CacheCleaner.KEEP_DIR]. */
    RESTORE_FAILED,
}

/** [backupFailed]: the kept files could not be copied aside, so nothing was cleared. */
data class TrimResult(val trimmed: Boolean, val backupFailed: Boolean, val kept: Map<String, Kept>)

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
     * Clears every app's cache, including navigation. Only on explicit user confirmation. It is the system's
     * own clearing and spares nothing: on Android 9 it empties `Android/data/<pkg>/cache` too. So the files in
     * [ProtectedCache] are copied aside first and put back after; when they cannot be copied, nothing is cleared.
     */
    suspend fun trimAll(root: String = externalRoot()): TrimResult {
        val entries = ProtectedCache.ENTRIES
        val saved = privileged.exec(backupCommand(entries, root))
        val savedLines = saved.out.lines().map { it.trim() }
        val allSaved = saved.ok && entries.all { e -> savedLines.any { it.startsWith("keep ${e.pkg} saved ") } }
        if (!allSaved) {
            L.w("Cache", "trim all caches: not done, the kept files could not be copied: exit ${saved.code}: ${saved.out.take(300)}")
            return TrimResult(trimmed = false, backupFailed = true, kept = emptyMap())
        }
        val trimmed = privileged.exec("pm trim-caches 999G").ok
        // Even when the trim failed: it may have got some way.
        val back = privileged.exec(restoreCommand(entries, root))
        val backLines = back.out.lines().map { it.trim() }
        val kept = entries.associate { e ->
            val word = backLines.firstOrNull { it.startsWith("restore ${e.pkg} ") }?.substringAfterLast(' ')
            e.pkg to when {
                !back.ok -> Kept.RESTORE_FAILED
                word == "restored" -> Kept.RESTORED
                word == "untouched" -> Kept.UNTOUCHED
                word == "nothing" -> Kept.NOTHING
                else -> Kept.RESTORE_FAILED
            }
        }
        L.i("Cache", "trim all caches: trimmed $trimmed, kept files $kept" + if (Kept.RESTORE_FAILED in kept.values) ", copies left in $KEEP_DIR" else "")
        return TrimResult(trimmed, backupFailed = false, kept = kept)
    }

    companion object {
        private const val GIVE_UP_AFTER = 3
        private const val EMPTY_DIR_KB = 4L
        private const val DEFAULT_ROOT = "/storage/emulated/0"

        /** Where [trimAll] keeps the copies; shell and root may write there, no cleaning touches it. */
        const val KEEP_DIR = "/data/local/tmp/mcleaner-keep"

        private fun keepDirs(e: ProtectedCache.Entry, root: String) =
            "d=${shellQuote("$root/Android/data/${e.pkg}/cache")}; b=${shellQuote("$KEEP_DIR/${e.pkg}")}"

        /**
         * Copies the kept files at the top of each app's cache folder to [KEEP_DIR] and compares the copies byte
         * for byte. Prints `keep <pkg> saved N`; on any failure `keep <pkg> failed` and stops there.
         */
        fun backupCommand(entries: List<ProtectedCache.Entry>, root: String): String = entries.joinToString("\n") { e ->
            val globs = e.files.joinToString(" ") { "\"\$d\"/$it" }
            val fail = "{ echo \"keep ${e.pkg} failed\"; exit 0; }"
            "${keepDirs(e, root)}; rm -rf \"\$b\"; mkdir -p \"\$b\" || $fail; n=0; " +
                "for f in $globs; do [ -f \"\$f\" ] || continue; { cp \"\$f\" \"\$b/\" && cmp -s \"\$f\" \"\$b/\${f##*/}\"; } || $fail; n=\$((n + 1)); done; " +
                "echo \"keep ${e.pkg} saved \$n\""
        }

        /**
         * Puts the copies back if the cleaning took any of them, else leaves the folder alone: a base the app
         * still has is never overwritten. Each file is copied beside its place and renamed over it, so the app
         * never sees half a file; the base itself goes last (`ls -r`: shortCut-wal, shortCut-shm, shortCut).
         * Prints `restore <pkg> restored|untouched|nothing|failed`; a failed return keeps the copies.
         */
        fun restoreCommand(entries: List<ProtectedCache.Entry>, root: String): String = entries.joinToString("\n") { e ->
            "${keepDirs(e, root)}; " +
                "if [ -z \"\$(ls \"\$b\" 2>/dev/null)\" ]; then echo \"restore ${e.pkg} nothing\"; rmdir \"\$b\" 2>/dev/null; " +
                "else m=0; for n in \$(ls \"\$b\"); do [ -e \"\$d/\$n\" ] || m=1; done; " +
                "if [ \$m = 0 ]; then echo \"restore ${e.pkg} untouched\"; rm -rf \"\$b\"; " +
                "else mkdir -p \"\$d\"; r=restored; for n in \$(ls -r \"\$b\"); do " +
                "{ cp \"\$b/\$n\" \"\$d/.\$n.mcleaner\" && mv -f \"\$d/.\$n.mcleaner\" \"\$d/\$n\" && cmp -s \"\$b/\$n\" \"\$d/\$n\"; } || r=failed; done; " +
                "echo \"restore ${e.pkg} \$r\"; if [ \$r = restored ]; then rm -rf \"\$b\"; fi; fi; fi"
        }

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
