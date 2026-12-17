package app.mcleaner.core.storage

/**
 * The folder counts of one session: finished listings by path and the counts running now. A count cannot be
 * stopped once started (du runs in the shell until done or timed out), so a folder is never counted twice at
 * once, and [invalidate] drops the cache (and, when asked, the results of the counts running) instead of
 * stopping them. Not thread-safe: use from one thread.
 */
class FolderCounts {
    private var nextToken = 0
    private val running = HashMap<String, Int>()
    private val stale = HashSet<Int>()
    private val done = HashMap<String, FolderListing>()

    val listings: Map<String, FolderListing> get() = done.toMap()
    val counting: Set<String> get() = running.keys.toSet()

    /** A token for a new count of [path]; null when it is cached or already being counted. */
    fun begin(path: String): Int? {
        if (path in done || path in running) return null
        val token = nextToken++
        running[path] = token
        return token
    }

    /** Stores [listing] (null: the count failed) unless [invalidate] dropped its count; true when stored. */
    fun finish(path: String, token: Int, listing: FolderListing?): Boolean {
        if (running[path] == token) running.remove(path)
        if (stale.remove(token) || listing == null) return false
        done[path] = listing
        return true
    }

    /**
     * Forgets the finished listings. The counts running now go on either way; their results are kept with
     * [keepRunning] («Обновить»: they started moments ago) and dropped without it (Shizuku came or went:
     * counted the other way).
     */
    fun invalidate(keepRunning: Boolean = false) {
        done.clear()
        if (!keepRunning) stale += running.values
    }
}
