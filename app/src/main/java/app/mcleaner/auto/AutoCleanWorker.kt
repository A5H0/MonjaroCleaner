package app.mcleaner.auto

import android.content.Context
import android.os.SystemClock
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.mcleaner.MCleanerApp
import app.mcleaner.core.junk.AutoCleanSchedule
import app.mcleaner.core.log.L
import app.mcleaner.domain.AutoCleaner
import java.util.concurrent.TimeUnit

/**
 * «Чистить мусор автоматически»: each run only checks whether a cleanup is due (see [AutoCleanSchedule]). The unit
 * is switched off after every drive, so a check follows every start; the periodic one covers long drives and a
 * unit that only slept.
 */
class AutoCleanWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val outcome = (applicationContext as MCleanerApp).container.autoCleaner.runIfDue()
        L.i("AutoClean", "check ($tags, attempt $runAttemptCount): $outcome")
        if (outcome == AutoCleaner.Outcome.TOO_EARLY && PERIODIC_TAG !in tags) {
            // Not retry(): its growing pauses would miss the end of the wait, and with it a short drive. APPEND: the
            // new check starts counting when this one ends; REPLACE would cancel this one.
            enqueueOnce(applicationContext, AutoCleanSchedule.tryAgainDelayMs(SystemClock.elapsedRealtime()), "again", ExistingWorkPolicy.APPEND_OR_REPLACE)
            return Result.success()
        }
        return if (AutoCleaner.tryAgain(outcome, runAttemptCount)) Result.retry() else Result.success()
    }

    companion object {
        private const val PERIODIC = "auto-clean-periodic"
        private const val PERIODIC_TAG = "periodic"
        private const val ONCE = "auto-clean-once"
        private const val CHECK_HOURS = 3L

        /** Time to change one's mind after touching the setting: what is deleted does not come back. */
        private const val AFTER_CHANGE_MS = 5 * 60_000L

        fun schedule(context: Context, enabled: Boolean) {
            val wm = WorkManager.getInstance(context)
            if (!enabled) {
                wm.cancelUniqueWork(PERIODIC)
                wm.cancelUniqueWork(ONCE)
                return
            }
            val request = PeriodicWorkRequestBuilder<AutoCleanWorker>(CHECK_HOURS, TimeUnit.HOURS)
                .setInitialDelay(CHECK_HOURS, TimeUnit.HOURS)
                .setBackoffCriteria(BackoffPolicy.LINEAR, 5, TimeUnit.MINUTES)
                .addTag(PERIODIC_TAG)
                .build()
            wm.enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP, request)
        }

        /** After a start of the unit. REPLACE: a check left from the previous drive starts its wait afresh. */
        fun checkAfterStart(context: Context) = checkOnce(context, 0, "start")

        fun checkAfterChange(context: Context) = checkOnce(context, AFTER_CHANGE_MS, "setting")

        private fun checkOnce(context: Context, atLeastMs: Long, tag: String) = enqueueOnce(
            context, maxOf(atLeastMs, AutoCleanSchedule.startDelayMs(SystemClock.elapsedRealtime())), tag, ExistingWorkPolicy.REPLACE,
        )

        private fun enqueueOnce(context: Context, delay: Long, tag: String, policy: ExistingWorkPolicy) {
            val request = OneTimeWorkRequestBuilder<AutoCleanWorker>()
                .setInitialDelay(delay, TimeUnit.MILLISECONDS)
                .setBackoffCriteria(BackoffPolicy.LINEAR, 5, TimeUnit.MINUTES)
                .addTag(tag)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(ONCE, policy, request)
        }
    }
}
