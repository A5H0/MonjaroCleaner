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
 * After MCleaner starts with the unit: apps with autostart turned off that came up anyway (opened since, so no
 * longer marked stopped) are stopped again, so they stay off for the next boot too. Needs Shizuku.
 */
class AutostartEnforceWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val c = (applicationContext as MCleanerApp).container
        val off = c.settings.current().noAutostart
        if (off.isEmpty()) return Result.success()
        c.access.refresh()
        val ready = withTimeoutOrNull(60_000) { c.access.state.first { it.ready } } != null
        L.i("Autostart", "enforce ${off.size} app(s), full mode ready $ready, attempt $runAttemptCount")
        if (!ready) return if (runAttemptCount < 3) Result.retry() else Result.success()
        val protected = c.carProtectedPackages()
        val listed = c.autostart.apps().filter { it.packageName in off }
        // Listed but protected (e.g. from an imported settings file): take it off the list instead of stopping it.
        listed.filter { !app.mcleaner.core.autostart.AutostartPolicy.mayKeepStopped(it, applicationContext.packageName, protected) }.forEach {
            L.w("Autostart", "${it.packageName} is protected: removed from the no-autostart list")
            c.settings.setNoAutostart(it.packageName, false)
        }
        listed.filter { !it.stopped && app.mcleaner.core.autostart.AutostartPolicy.mayKeepStopped(it, applicationContext.packageName, protected) }
            .forEach { c.autostart.keepFromStarting(it) }
        return Result.success()
    }

    companion object {
        private const val NAME = "autostart-enforce"

        /** 90 s after the start signal: Shizuku is usually up by then (it is started 5–20 s after boot). */
        fun enqueue(context: Context) {
            val request = OneTimeWorkRequestBuilder<AutostartEnforceWorker>()
                .setInitialDelay(90, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(NAME, ExistingWorkPolicy.REPLACE, request)
        }
    }
}
