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
     * What the app takes of the internal storage: its data, plus the program only when the APK lies on /data
     * (user apps, updated system apps). A built-in app's program sits on the read-only /system partition.
     */
    fun onData(r: AppStorageRow, codeOnData: Boolean): Long? =
        if (total(r) == null) null else (if (codeOnData) r.appBytes ?: 0 else 0) + (r.dataBytes ?: 0)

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
