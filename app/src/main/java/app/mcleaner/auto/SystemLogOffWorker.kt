package app.mcleaner.auto

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.mcleaner.MCleanerApp
import app.mcleaner.core.log.L
import app.mcleaner.privileged.ShizukuState
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.TimeUnit

/** After MCleaner starts with the unit and «запись логов» is off: the firmware started logcat_sdcard again, stop it. */
class SystemLogOffWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val c = (applicationContext as MCleanerApp).container
        if (!c.settings.current().systemLogOff) return Result.success()
        c.shizuku.refresh()
        val ready = withTimeoutOrNull(60_000) { c.shizuku.state.first { it == ShizukuState.READY } } != null
        L.i("SysLog", "keep off after start, Shizuku ready $ready, attempt $runAttemptCount")
        if (!ready) return if (runAttemptCount < 3) Result.retry() else Result.success()
        c.systemLogger.keepOff()
        return Result.success()
    }

    companion object {
        private const val NAME = "system-log-off"

        /** 60 s after the start signal: Shizuku is usually up by then. */
        fun enqueue(context: Context) {
            val request = OneTimeWorkRequestBuilder<SystemLogOffWorker>().setInitialDelay(60, TimeUnit.SECONDS).build()
            WorkManager.getInstance(context).enqueueUniqueWork(NAME, ExistingWorkPolicy.REPLACE, request)
        }
    }
}
