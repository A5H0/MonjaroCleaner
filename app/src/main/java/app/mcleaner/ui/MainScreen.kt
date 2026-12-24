package app.mcleaner.ui

import app.mcleaner.core.access.RootState
import app.mcleaner.core.i18n.tr
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.PowerSettingsNew
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.MonitorHeart
import androidx.compose.material.icons.outlined.CleaningServices
import androidx.compose.material.icons.outlined.PieChart
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mcleaner.ui.about.AboutScreen
import app.mcleaner.ui.apps.AppsScreen
import app.mcleaner.ui.cleanup.CleanupScreen
import app.mcleaner.ui.common.FullModeBanner
import app.mcleaner.ui.common.container
import app.mcleaner.ui.overview.OverviewScreen
import app.mcleaner.ui.settings.SettingsScreen
import app.mcleaner.ui.update.UpdateDialog

private enum class Tab(private val ru: String, private val en: String, val icon: ImageVector) {
    OVERVIEW("Обзор", "Overview", Icons.Outlined.Speed),
    APPS("Приложения", "Apps", Icons.Outlined.Apps),
    DIAGNOSTICS("Диагностика", "Diagnostics", Icons.Outlined.MonitorHeart),
    CLEANUP("Очистка", "Cleanup", Icons.Outlined.CleaningServices),
    STORAGE("Место", "Storage", Icons.Outlined.PieChart),
    MAINTENANCE("Обслуживание", "Maintenance", Icons.Outlined.Build),
    AUTOSTART("Автозапуск", "Autostart", Icons.Outlined.PowerSettingsNew),
    JOURNAL("Журнал", "Journal", Icons.Outlined.Description),
    SETTINGS("Настройки", "Settings", Icons.Outlined.Settings),
    ABOUT("О программе", "About", Icons.Outlined.Info),
    ;
    val title: String get() = tr(ru, en)
}

@Composable
fun MainScreen() {
    val c = container()
    val context = LocalContext.current
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val access by c.access.state.collectAsStateWithLifecycle()
    LaunchedEffect(tab) { app.mcleaner.core.log.L.i("UI", "tab ${Tab.entries[tab].name}") }

    var wasFull by remember { mutableStateOf(false) }
    LaunchedEffect(access.ready) {
        if (access.ready) {
            c.apps.ensureGrants()
            runCatching { c.syncSettingsBackup() } // file access may have just been granted; I/O runs on Dispatchers.IO
            c.updates.cleanupStaged()
            // A check of the launcher's icon order cut short by MCleaner's end goes on.
            c.launcherWatch.resume()
            runCatching { c.backgroundLimiter.reapply(c.settings.current().noBackground, c.backgroundRestrictable()) }
        }
        if (wasFull && !access.ready) {
            Toast.makeText(context, tr("Полный режим пропал — базовый режим", "Full mode is gone — basic mode"), Toast.LENGTH_LONG).show()
        }
        wasFull = access.ready
    }

    Row(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        SideMenu(selected = tab, onSelect = { tab = it })
        Column(Modifier.weight(1f).fillMaxHeight().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (!access.ready && access.root != RootState.CONNECTING && tab != Tab.SETTINGS.ordinal && tab != Tab.ABOUT.ordinal && tab != Tab.MAINTENANCE.ordinal && tab != Tab.JOURNAL.ordinal && tab != Tab.AUTOSTART.ordinal) {
                FullModeBanner(access) { tab = Tab.SETTINGS.ordinal }
            }
            Box(Modifier.weight(1f)) {
                when (Tab.entries[tab]) {
                    Tab.OVERVIEW -> OverviewScreen()
                    Tab.APPS -> AppsScreen()
                    Tab.DIAGNOSTICS -> app.mcleaner.ui.diagnostics.DiagnosticsScreen()
                    Tab.CLEANUP -> CleanupScreen()
                    Tab.STORAGE -> app.mcleaner.ui.storage.StorageScreen()
                    Tab.MAINTENANCE -> app.mcleaner.ui.maintenance.MaintenanceScreen()
                    Tab.AUTOSTART -> app.mcleaner.ui.autostart.AutostartScreen()
                    Tab.JOURNAL -> app.mcleaner.ui.journal.JournalScreen()
                    Tab.SETTINGS -> SettingsScreen()
                    Tab.ABOUT -> AboutScreen()
                }
            }
        }
    }
    UpdateDialog(c.updates)
}

/** Wide side menu with icon and full label, like the head unit's own settings. */
@Composable
private fun SideMenu(selected: Int, onSelect: (Int) -> Unit) {
    Column(
        Modifier.fillMaxHeight().width(220.dp).padding(start = 12.dp, top = 12.dp, bottom = 12.dp)
            .clip(androidx.compose.foundation.shape.RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surface)
            // Eleven sections: on a 720-pixel screen with system bars they may not all fit.
            .verticalScroll(androidx.compose.foundation.rememberScrollState())
            .padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Tab.entries.forEachIndexed { i, t ->
            val active = i == selected
            Row(
                Modifier.fillMaxWidth().heightIn(min = 56.dp)
                    .clip(androidx.compose.foundation.shape.RoundedCornerShape(12.dp))
                    .background(if (active) MaterialTheme.colorScheme.primary.copy(alpha = 0.22f) else androidx.compose.ui.graphics.Color.Transparent)
                    .selectable(selected = active, onClick = { onSelect(i) }, role = androidx.compose.ui.semantics.Role.Tab)
                    .padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                val tint = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                Icon(t.icon, contentDescription = null, tint = tint, modifier = Modifier.size(26.dp))
                Text(t.title, color = tint, fontSize = 17.sp, maxLines = 1)
            }
        }
    }
}
