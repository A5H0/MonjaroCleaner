package app.mcleaner.core.storage

/**
 * The folder counts of one session: finished listings by path and the counts running now. A count cannot be
 * stopped once started (du runs in the shell until done or timed out), so a folder is never counted twice at
 * once, and [invalidate] («Обновить», Shizuku came or went) drops the cache and the results of counts started
 * before it instead of stopping them. Not thread-safe: use from one thread.
 */
class FolderCounts {
    private var generation = 0
    private val running = HashMap<String, Int>()
    private val done = HashMap<String, FolderListing>()

    val listings: Map<String, FolderListing> get() = done.toMap()
    val counting: Set<String> get() = running.keys.toSet()

    /** A token for a new count of [path]; null when it is cached or already being counted. */
    fun begin(path: String): Int? {
        if (path in done || path in running) return null
        running[path] = generation
        return generation
    }

    /** Stores [listing] (null: the count failed) unless [token] predates [invalidate]; true when stored. */
    fun finish(path: String, token: Int, listing: FolderListing?): Boolean {
        if (running[path] == token) running.remove(path)
        if (token != generation || listing == null) return false
        done[path] = listing
        return true
    }

    fun invalidate() {
        generation++
        done.clear()
    }
}
