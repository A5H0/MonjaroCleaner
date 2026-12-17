package app.mcleaner.core.storage

import app.mcleaner.core.junk.AppStorageRow
import app.mcleaner.core.parse.ExternalCacheParser

/** The internal storage (StatFs of /data; the shared storage /sdcard lives on it too). */
data class VolumeSpace(val totalBytes: Long, val freeBytes: Long) {
    val usedBytes: Long get() = (totalBytes - freeBytes).coerceAtLeast(0)
}

/** «Место» → «Приложения»: what each app takes, from the system's storage stats. */
object AppSpace {
    /** Program, its data without the cache, and the cache: the three parts shown for one app. */
    data class Split(val program: Long, val data: Long, val cache: Long)

    /** Program plus data (data includes the cache); null when the system reported neither. */
    fun total(r: AppStorageRow): Long? =
        if (r.appBytes == null && r.dataBytes == null) null else (r.appBytes ?: 0) + (r.dataBytes ?: 0)

    /**
     * All apps together. Packages that share a UID (Media Storage and MTP Host, the system apps of UID 1000) each
     * report the whole UID's storage, so each UID counts once. Packages missing from [uidOf] count on their own.
     */
    fun sumByUid(rows: List<AppStorageRow>, uidOf: Map<String, Int>): Long =
        byUid(rows, uidOf).sumOf { group -> group.maxOf { total(it) ?: 0L } }

    /**
     * The cache of all apps together: the system's figure is the whole UID's (once per UID), while each package's
     * `Android/data/<pkg>/cache` is its own; per UID the bigger of the two, as [cache] does per app.
     */
    fun cacheByUid(rows: List<AppStorageRow>, uidOf: Map<String, Int>): Long =
        byUid(rows, uidOf).sumOf { group ->
            val stats = group.mapNotNull { it.cacheBytes }.maxOrNull()
            val external = group.mapNotNull { it.externalCacheBytes }.takeIf { it.isNotEmpty() }?.sum()
            ExternalCacheParser.combine(stats, external) ?: 0L
        }

    /** Rows grouped by UID; a package missing from [uidOf] is a group of its own. */
    private fun byUid(rows: List<AppStorageRow>, uidOf: Map<String, Int>): Collection<List<AppStorageRow>> =
        rows.groupBy { r -> uidOf[r.packageName]?.let { "uid:$it" } ?: "pkg:${r.packageName}" }.values

    /** The other packages of [r]'s UID: their size is the same storage, reported once per package. */
    fun sharingUid(r: AppStorageRow, rows: List<AppStorageRow>, uidOf: Map<String, Int>): List<AppStorageRow> {
        val uid = uidOf[r.packageName] ?: return emptyList()
        return rows.filter { it.packageName != r.packageName && uidOf[it.packageName] == uid }
    }

    /** The bigger of the system's cache figure and `Android/data/<pkg>/cache`, as on the other screens. */
    fun cache(r: AppStorageRow): Long? = ExternalCacheParser.combine(r.cacheBytes, r.externalCacheBytes)

    /** Largest first; apps whose size is unknown (no usage access) at the end; then by name. */
    fun sorted(rows: List<AppStorageRow>): List<AppStorageRow> =
        rows.sortedWith(
            compareBy<AppStorageRow> { total(it) == null }
                .thenByDescending { total(it) ?: 0L }
                .thenBy { it.label.lowercase() }
                .thenBy { it.packageName },
        )

    /**
     * Program, data and cache adding up to [total]. Only the system's own cache figure is split off the data:
     * the external cache lies on shared storage, which the firmware may or may not count in the data.
     */
    fun split(r: AppStorageRow): Split {
        val data = (r.dataBytes ?: 0).coerceAtLeast(0)
        val cache = (r.cacheBytes ?: 0).coerceIn(0, data)
        return Split(program = (r.appBytes ?: 0).coerceAtLeast(0), data = data - cache, cache = cache)
    }

    /** [part] of [whole] as 0..1, for the bars. */
    fun share(part: Long?, whole: Long): Float =
        if (part == null || whole <= 0 || part <= 0) 0f else (part.toDouble() / whole).coerceIn(0.0, 1.0).toFloat()
}
