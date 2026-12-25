package app.mcleaner.domain

import app.mcleaner.core.i18n.tr
import app.mcleaner.core.junk.AutoCleanFrequency
import app.mcleaner.core.junk.AutoCleanResult
import app.mcleaner.core.junk.AutoCleanSchedule
import app.mcleaner.core.junk.JunkItem
import app.mcleaner.core.log.L
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/** «Чистить мусор автоматически»: one run, if it is time for one. Never shows anything; the result goes to [save]. */
class AutoCleaner(
    private val cleaner: JunkCleaner,
    /** Shared with «Найти мусор»: while a scan or a delete by hand is running, this one does not start. */
    private val lock: Mutex,
    private val plan: suspend () -> Plan,
    private val inUse: suspend () -> Set<String>?,
    private val ready: suspend () -> Boolean,
    private val save: suspend (AutoCleanResult) -> Unit,
    private val now: () -> Long,
    private val uptimeMs: () -> Long,
    /** WorkManager stops a job after 10 minutes. */
    private val timeoutMs: Long = 8 * 60_000L,
) {
    data class Plan(
        val frequency: AutoCleanFrequency,
        val systemLogs: Boolean,
        val whitelist: Set<String>,
        val lastRunMs: Long?,
        /** Folders the user keeps out of cleanup: this run never touches them either. */
        val excluded: Set<String> = emptySet(),
    )

    enum class Outcome { NOT_DUE, TOO_EARLY, NOT_READY, BUSY, DONE, FAILED }

    suspend fun runIfDue(): Outcome {
        notNow(plan())?.let { return it }
        // Before the lock: it may wait for Shizuku, and nobody should wait for that.
        if (!ready()) return Outcome.NOT_READY
        if (!lock.tryLock()) return Outcome.BUSY
        try {
            // Read again under the lock: two checks at once (the start one and the periodic one) must not both run.
            val p = plan()
            return notNow(p) ?: run(p)
        } finally {
            lock.unlock()
        }
    }

    private fun notNow(p: Plan): Outcome? = when {
        p.frequency == AutoCleanFrequency.OFF -> Outcome.NOT_DUE
        AutoCleanSchedule.tooEarly(now(), uptimeMs()) -> Outcome.TOO_EARLY
        !AutoCleanSchedule.due(p.frequency, p.lastRunMs, now(), uptimeMs()) -> Outcome.NOT_DUE
        else -> null
    }

    private suspend fun run(p: Plan): Outcome {
        // Deleted files do not come back: whatever stops the run, what is gone by then is reported.
        val removed = java.util.Collections.synchronizedList(mutableListOf<JunkItem>())
        return try {
            L.i(TAG, "start: ${p.frequency}, system logs ${p.systemLogs}, last run ${p.lastRunMs}")
            val r = withTimeout(timeoutMs) { clean(p, removed) }
            save(r)
            L.i(TAG, r.text { "$it B" })
            Outcome.DONE
        } catch (e: TimeoutCancellationException) {
            fail(tr("не успело за ${timeoutMs / 60_000} минут, продолжим позже", "not finished in ${timeoutMs / 60_000} minutes, will go on later"), removed, e)
        } catch (e: CancellationException) {
            // The setting was changed, or Android stopped the job.
            if (removed.isNotEmpty()) fail(tr("прервано", "interrupted"), removed, e)
            throw e
        } catch (e: Exception) {
            fail(e.message ?: e.javaClass.simpleName, removed, e)
        }
    }

    private suspend fun clean(p: Plan, removed: MutableList<JunkItem>): AutoCleanResult {
        val busy = inUse()
        val items = cleaner.scanAuto(p.whitelist, busy, p.systemLogs, p.excluded)
        L.i(TAG, "found: " + items.groupBy { it.category }.entries.joinToString { (k, v) -> "$k ${v.size} items ${v.sumOf { it.sizeBytes }} B" })
        cleaner.deleteItems(items, busy.orEmpty(), p.whitelist, p.excluded) { removed += it }
        return AutoCleanResult(now(), removed.size, removed.sumOf { it.sizeBytes }, items.size - removed.size)
    }

    private suspend fun fail(why: String, removed: List<JunkItem>, e: Exception): Outcome {
        val r = AutoCleanResult(now(), removed.size, removed.sumOf { it.sizeBytes }, error = why)
        L.w(TAG, r.text { "$it B" }, e)
        // Android may be stopping the job right now.
        withContext(NonCancellable) { save(r) }
        return Outcome.FAILED
    }

    companion object {
        private const val TAG = "AutoClean"

        /** Tries after a start (5, 10, 15… minutes apart) while someone cleans by hand or Shizuku is not up. */
        private const val MAX_TRIES = 6

        /**
         * Whether the same check should come again soon, or wait for the next one. Too early always does: with the
         * clock jumping from 1970 to today WorkManager may start a delayed check minutes ahead of time.
         */
        fun tryAgain(outcome: Outcome, attempt: Int): Boolean = when (outcome) {
            Outcome.TOO_EARLY -> true
            Outcome.BUSY, Outcome.NOT_READY -> attempt < MAX_TRIES
            Outcome.NOT_DUE, Outcome.DONE, Outcome.FAILED -> false
        }
    }
}
