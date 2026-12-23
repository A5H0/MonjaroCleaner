package app.mcleaner.auto

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import app.mcleaner.MCleanerApp
import app.mcleaner.MainActivity
import app.mcleaner.R
import app.mcleaner.core.access.RootLoss
import app.mcleaner.core.i18n.tr

/** Notifications about how MCleaner gets its full mode. Without a sound: the user may be driving. */
object AccessNotices {
    private const val ROOT_LOST_ID = 5
    private const val SHIZUKU_REMOVED_ID = 6

    fun shizukuRemoved(context: Context) = show(
        context, SHIZUKU_REMOVED_ID,
        tr("Shizuku удалён", "Shizuku removed"),
        tr("MCleaner работает через root, Shizuku больше не нужен.", "MCleaner works through root, Shizuku is no longer needed."),
    )

    /** [next]: what is left to do with Shizuku. */
    fun rootLost(context: Context, next: RootLoss.Next) = show(
        context, ROOT_LOST_ID,
        tr("Root пропал — полный режим не работает", "Root is gone — the full mode does not work"),
        when (next) {
            RootLoss.Next.OFFER_INSTALL -> tr(
                "Разрешите MCleaner доступ в менеджере root или верните Shizuku: «Настройки» → «Полный режим» → «Установить Shizuku».",
                "Allow MCleaner in the root manager or bring Shizuku back: Settings → Full mode → Install Shizuku.",
            )
            RootLoss.Next.OFFER_GRANT -> tr(
                "Разрешите MCleaner доступ в менеджере root или в Shizuku: «Настройки» → «Полный режим» → «Запросить разрешение».",
                "Allow MCleaner in the root manager or in Shizuku: Settings → Full mode → Request permission.",
            )
            else -> tr(
                "Разрешите MCleaner доступ в менеджере root или запустите Shizuku: «Настройки» → «Полный режим».",
                "Allow MCleaner in the root manager or start Shizuku: Settings → Full mode.",
            )
        },
    )

    fun cancelRootLost(context: Context) = context.getSystemService(NotificationManager::class.java).cancel(ROOT_LOST_ID)

    private fun show(context: Context, id: Int, title: String, text: String) {
        val open = PendingIntent.getActivity(
            context, 0, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val n = NotificationCompat.Builder(context, MCleanerApp.CHANNEL_RESULT)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        runCatching { context.getSystemService(NotificationManager::class.java).notify(id, n) }
    }
}
