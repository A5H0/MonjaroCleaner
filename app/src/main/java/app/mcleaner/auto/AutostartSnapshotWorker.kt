package app.mcleaner.auto

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.mcleaner.MCleanerApp
import app.mcleaner.core.log.L
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.TimeUnit

/**
 * Two minutes after MCleaner starts with the unit: save how apps started in this boot (see
 * [app.mcleaner.data.AutostartRepository.recordBoot]). Reading the system log needs Shizuku, which is usually
 * up by then; otherwise a few retries.
 */
class AutostartSnapshotWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val c = (applicationContext as MCleanerApp).container
        c.access.refresh()
        val ready = withTimeoutOrNull(30_000) { c.access.state.first { it.ready } } != null
        if (!ready) {
            L.i("Autostart", "snapshot: full mode not ready, attempt $runAttemptCount")
            return if (runAttemptCount < 4) Result.retry() else Result.success()
        }
        c.autostart.recordBoot()
        return Result.success()
    }

    companion object {
        private const val NAME = "autostart-snapshot"

        /** [replace] at the start of a boot: a snapshot left from the previous drive would run too early. */
        fun enqueue(context: Context, replace: Boolean = false) {
            val request = OneTimeWorkRequestBuilder<AutostartSnapshotWorker>()
                .setInitialDelay(2, TimeUnit.MINUTES)
                .setBackoffCriteria(androidx.work.BackoffPolicy.LINEAR, 60, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(NAME, if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP, request)
        }
    }
}
