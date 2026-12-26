package app.mcleaner.auto

import app.mcleaner.core.log.L
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.mcleaner.MCleanerApp
import app.mcleaner.MainActivity
import app.mcleaner.R
import app.mcleaner.core.adb.AdbStartResult
import app.mcleaner.core.i18n.tr
import app.mcleaner.privileged.AdbAutostart
import app.mcleaner.privileged.ShizukuState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.TimeUnit

/**
 * «Запускать Shizuku автоматически»: after boot, on app start and on screen-on, if Shizuku is not running,
 * start it through the head unit's own network ADB. adbd may come up late after boot, hence the retries.
 */
class ShizukuAutostartWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val c = (applicationContext as MCleanerApp).container
        if (!ENABLED || !c.settings.current().shizukuAutostart) return Result.success()

        // Own root makes Shizuku unnecessary, unless another app lives on it. Root may take a moment after the boot.
        if (c.settings.current().rootEnabled) {
            c.root.refresh()
            withTimeoutOrNull(ROOT_WAIT_MS) { c.root.state.first { it == app.mcleaner.core.access.RootState.READY } }
            if (!c.shizukuRemover.startStillNeeded()) return Result.success()
        }
        c.shizuku.refresh()
        val state = withTimeoutOrNull(2_000) { c.shizuku.state.first { it != ShizukuState.NOT_RUNNING } } ?: c.shizuku.state.value
        L.i("Autostart", "worker run: Shizuku $state, attempt $runAttemptCount")
        if (state != ShizukuState.NOT_RUNNING) return Result.success() // running, or not installed: nothing to do

        val r = c.adbAutostart.startShizuku(AdbAutostart.BACKGROUND_AUTH_WAIT_MS)
        L.i("Autostart", "network ADB start: $r")
        return when (r) {
            AdbStartResult.Started -> {
                delay(2_000)
                c.shizuku.refresh()
                cancelProblemNotification()
                Result.success()
            }
            AdbStartResult.NoNetworkAdb, is AdbStartResult.Failed ->
                if (runAttemptCount < MAX_RETRIES) Result.retry() else giveUp(r)
            AdbStartResult.NotAuthorized -> giveUp(r) // nobody to tap «Разрешить» in the background
        }
    }

    private fun giveUp(r: AdbStartResult): Result {
        L.w("Autostart", "gave up after ${runAttemptCount + 1} attempt(s): $r")
        val text = when (r) {
            AdbStartResult.NoNetworkAdb -> tr(
                "ADB по сети недоступен после перезагрузки. Запустите Shizuku вручную или включите ADB по сети.",
                "Network ADB is not available after reboot. Start Shizuku manually or enable network ADB.",
            )
            AdbStartResult.NotAuthorized -> tr(
                "Откройте MCleaner → «Настройки» → «Полный режим» → «Запустить Shizuku сейчас» и подтвердите «Разрешить отладку».",
                "Open MCleaner → Settings → Full mode → Start Shizuku now and confirm «Allow USB debugging».",
            )
            is AdbStartResult.Failed -> tr("Не удалось запустить Shizuku: ${r.details}", "Could not start Shizuku: ${r.details}")
            AdbStartResult.Started -> return Result.success()
        }
        val open = PendingIntent.getActivity(
            applicationContext, 0, Intent(applicationContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val n = NotificationCompat.Builder(applicationContext, MCleanerApp.CHANNEL_RESULT)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(tr("Shizuku не запущен", "Shizuku is not running"))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        runCatching { applicationContext.getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, n) }
        return Result.success()
    }

    private fun cancelProblemNotification() {
        applicationContext.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
    }

    companion object {
        /** This fork works through ADB itself ([app.mcleaner.privileged.AdbPrivileged]): work left from before does nothing. */
        private val ENABLED get() = false
        private const val WORK_NAME = "shizuku-autostart"
        private const val ROOT_WAIT_MS = 60_000L
        private const val MAX_RETRIES = 6 // ~30 s apart, linear: about 10 minutes after boot
        private const val NOTIFICATION_ID = 4

        /**
         * KEEP: app start and screen-on may fire together; one attempt chain is enough. [replace] at the start of a
         * boot: a chain left from the previous drive would run at once with its retries used up.
         */
        fun enqueue(context: Context, delayMs: Long = 0, replace: Boolean = false) {
            val request = OneTimeWorkRequestBuilder<ShizukuAutostartWorker>()
                .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
                .setBackoffCriteria(BackoffPolicy.LINEAR, 30, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(WORK_NAME, if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP, request)
        }
    }
}
