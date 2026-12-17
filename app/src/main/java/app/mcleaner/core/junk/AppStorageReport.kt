package app.mcleaner.core.junk

import app.mcleaner.core.policy.BoostPolicy

/** One app's storage for the journal export; null when the system did not report it (no usage access). */
data class AppStorageRow(
    val packageName: String,
    val label: String,
    val isSystem: Boolean,
    val cacheBytes: Long?,
    val externalCacheBytes: Long?,
    val dataBytes: Long?,
    val appBytes: Long?,
)

/** `app-storage.txt` in the journal export: every app's cache, biggest first, car and whitelisted apps marked. */
object AppStorageReport {
    private fun cacheOf(r: AppStorageRow): Long? = when {
        r.cacheBytes == null -> r.externalCacheBytes
        r.externalCacheBytes == null -> r.cacheBytes
        else -> maxOf(r.cacheBytes, r.externalCacheBytes)
    }

    private fun kb(bytes: Long?): String = bytes?.let { (it / 1024).toString() } ?: "-"

    fun exportText(rows: List<AppStorageRow>, whitelist: Set<String>): String = buildString {
        val car = { r: AppStorageRow -> BoostPolicy.isCarSystem(r.packageName) }
        val total = rows.sumOf { cacheOf(it) ?: 0L }
        val carTotal = rows.filter(car).sumOf { cacheOf(it) ?: 0L }
        val wlTotal = rows.filter { it.packageName in whitelist }.sumOf { cacheOf(it) ?: 0L }
        appendLine("Cache total: ${kb(total)} KB; car apps ${kb(carTotal)} KB; whitelist ${kb(wlTotal)} KB")
        appendLine("Boost clears the cache of every app except car apps (com.ecarx., com.geely.), the whitelist and apps in use.")
        appendLine("Columns, KB: cache (the bigger of system stats and Android/data/<pkg>/cache), external cache, data (includes cache), app")
        rows.sortedWith(compareBy<AppStorageRow> { cacheOf(it) == null }.thenByDescending { cacheOf(it) ?: 0L }.thenBy { it.packageName })
            .forEach { r ->
                val tags = listOfNotNull("system".takeIf { r.isSystem }, "car".takeIf { car(r) }, "whitelist".takeIf { r.packageName in whitelist })
                append(kb(cacheOf(r))).append(' ').append(kb(r.externalCacheBytes)).append(' ')
                append(kb(r.dataBytes)).append(' ').append(kb(r.appBytes)).append(' ')
                append(r.packageName)
                if (r.label != r.packageName) append(" (").append(r.label).append(')')
                if (tags.isNotEmpty()) append(" [").append(tags.joinToString(", ")).append(']')
                append('\n')
            }
    }
}
