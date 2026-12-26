package app.mcleaner.data

import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import app.mcleaner.core.launcher.BaseApp
import app.mcleaner.core.launcher.PaneItem
import app.mcleaner.core.launcher.UsageScore
import app.mcleaner.core.log.L
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The app behind an icon of the all-apps window: [component] `pkg/cls` when known, [system]: came with the firmware, null when unknown. */
data class IconApp(
    val label: String,
    val pkg: String,
    val component: String?,
    val icon: ImageBitmap?,
    val system: Boolean? = null,
    val installedAt: Long = 0,
)

/** Icons, names and usage of the apps in the car launcher's all-apps window, from this device's PackageManager. */
class LauncherApps(private val context: Context) {
    private val pm: PackageManager get() = context.packageManager

    /**
     * The app of each cdu file ([items] by file name). The launcher's base names each title's intent; without it
     * (or for an app it names that is gone) the title is looked up among the launchable activities' labels. Null:
     * the base names an app that is not installed any more, the file is a leftover. A title nothing knows stays an
     * icon without a picture ([IconApp.pkg] empty): it is never taken for a leftover.
     */
    suspend fun resolve(items: Map<String, PaneItem>, base: List<BaseApp>): Map<String, IconApp?> = withContext(Dispatchers.IO) {
        val launchable = runCatching { pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0) }
            .getOrDefault(emptyList())
        val byComponent = launchable.associateBy { "${it.activityInfo.packageName}/${it.activityInfo.name}" }
        val byLabel = HashMap<String, ResolveInfo>()
        for (r in launchable) byLabel.putIfAbsent(label(r), r)
        val componentOf = base.associate { it.title to it.component }
        items.mapValues { (_, item) ->
            val component = componentOf[item.title]
            val r = component?.let { byComponent[it] } ?: byLabel[item.title]
            when {
                r != null -> IconApp(item.title, r.activityInfo.packageName, "${r.activityInfo.packageName}/${r.activityInfo.name}", bitmap { r.loadIcon(pm) })
                component != null && installed(component.substringBefore('/')) -> {
                    val pkg = component.substringBefore('/')
                    IconApp(item.title, pkg, component, bitmap { pm.getApplicationIcon(pkg) })
                }
                component != null -> null
                else -> IconApp(item.title, "", null, null)
            }?.let { app ->
                val info = app.pkg.takeIf { it.isNotEmpty() }?.let { runCatching { pm.getPackageInfo(it, 0) }.getOrNull() }
                app.copy(
                    system = info?.applicationInfo?.let { it.flags and ApplicationInfo.FLAG_SYSTEM != 0 },
                    installedAt = info?.firstInstallTime ?: 0,
                )
            }
        }
    }

    /** «Упорядочить»: a score per icon from the last [days] of usage; null without usage access. */
    suspend fun scores(components: Map<String, String?>, days: Int = 30): Map<String, Double>? = withContext(Dispatchers.IO) {
        runCatching {
            val usm = context.getSystemService(UsageStatsManager::class.java)
            val now = System.currentTimeMillis()
            val from = now - days * 24L * 3600_000L
            val events = usm.queryEvents(from, now)
            val e = UsageEvents.Event()
            val fronts = sequence {
                while (events.hasNextEvent()) {
                    events.getNextEvent(e)
                    // MOVE_TO_FOREGROUND on Android 9 (ACTIVITY_RESUMED later, the same value).
                    if (e.eventType == UsageEvents.Event.MOVE_TO_FOREGROUND) yield(UsageScore.Front(e.packageName, e.className))
                }
            }
            val launches = UsageScore.launches(fronts)
            val time = usm.queryUsageStats(UsageStatsManager.INTERVAL_BEST, from, now)
                .groupBy { it.packageName }.mapValues { (_, s) -> s.sumOf { it.totalTimeInForeground } }
            if (launches.byPackage.isEmpty() && time.isEmpty()) return@runCatching null
            L.i("Launcher", "usage: ${launches.byPackage.size} apps opened in $days days")
            UsageScore.scores(components, launches, time)
        }.onFailure { L.w("Launcher", "usage stats: ${it.message}") }.getOrNull()
    }

    private fun label(r: ResolveInfo) = runCatching { r.loadLabel(pm).toString() }.getOrDefault("")

    fun installed(pkg: String) = runCatching { pm.getPackageInfo(pkg, 0); true }.getOrDefault(false)

    private fun bitmap(load: () -> android.graphics.drawable.Drawable): ImageBitmap? =
        runCatching { load().toBitmap(96, 96).asImageBitmap() }.getOrNull()
}
