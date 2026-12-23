package app.mcleaner.ui.settings

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import app.mcleaner.AppContainer
import app.mcleaner.core.i18n.tr
import app.mcleaner.ui.common.MinTouch
import app.mcleaner.ui.common.SystemScreens
import app.mcleaner.ui.theme.Palette
import kotlinx.coroutines.launch

data class Perm(val title: String, val why: String, val granted: Boolean, val open: (Context) -> Unit)

/** What MCleaner needs and whether it has it; [refresh] reads it again. */
class Permissions(val list: List<Perm>, val refresh: () -> Unit) {
    val missing: Int get() = list.count { !it.granted }
}

/** Read again on return from the system screens. */
@Composable
fun rememberPermissions(c: AppContainer, full: Boolean): Permissions {
    var tick by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { tick++ }
    LaunchedEffect(full) { tick++ }

    return remember(tick) {
        Permissions(listOf(
            Perm(
                tr("Статистика использования", "Usage access"),
                tr("размер кэша приложений", "app cache sizes"),
                c.apps.hasUsageAccess(), SystemScreens::usageAccess,
            ),
            Perm(
                tr("Доступ к памяти", "Storage access"),
                tr("поиск мусора, резервная копия настроек, хранение версий", "junk search, settings backup, kept versions"),
                c.apps.hasAllFilesAccess(), SystemScreens::allFilesAccess,
            ),
            Perm(
                tr("Установка приложений", "Install apps"),
                tr("обновления MCleaner и установка Shizuku без полного режима", "MCleaner updates and installing Shizuku without the full mode"),
                c.apps.canInstallApps(),
            ) { ctx -> open(ctx, Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}"))) },
            Perm(
                tr("Без ограничений батареи", "No battery restrictions"),
                tr("чтобы система не останавливала автоускорение и слежение за памятью", "so the system does not stop auto-boost and memory watch"),
                c.apps.ignoresBatteryOptimizations(),
            ) { ctx ->
                @android.annotation.SuppressLint("BatteryLife")
                val direct = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}"))
                if (!open(ctx, direct)) open(ctx, Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            },
        )) { tick++ }
    }
}

/** «Разрешения»: each one and a way to grant it — all at once in the full mode, or one by one through the system screens. */
@Composable
fun PermissionsSection(c: AppContainer, full: Boolean, perms: Permissions) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    if (perms.missing > 0) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            if (full) tr("В полном режиме можно выдать всё одной кнопкой", "In the full mode everything can be granted with one tap")
            else tr("Без полного режима — по одному, через системные экраны", "Without the full mode — one by one, via system screens"),
            Modifier.weight(1f),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (full) {
            var granting by remember { androidx.compose.runtime.mutableStateOf(false) }
            Button(
                onClick = {
                    granting = true
                    scope.launch { try { c.apps.grantAll() } finally { granting = false; perms.refresh() } }
                },
                enabled = !granting,
                modifier = Modifier.heightIn(min = MinTouch),
            ) { Text(tr("Выдать все", "Grant all")) }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        perms.list.forEach { p ->
            Row(Modifier.fillMaxWidth().heightIn(min = MinTouch), verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    if (p.granted) Icons.Outlined.CheckCircle else Icons.Outlined.ErrorOutline,
                    contentDescription = null,
                    tint = if (p.granted) Palette.Good else Palette.Warn,
                )
                Column(Modifier.weight(1f).padding(start = 12.dp)) {
                    Text(p.title)
                    Text(p.why, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (!p.granted) {
                    OutlinedButton(onClick = { p.open(context) }, modifier = Modifier.heightIn(min = MinTouch)) {
                        Text(tr("Выдать", "Grant"))
                    }
                }
            }
        }
    }
}

private fun open(ctx: Context, intent: Intent): Boolean =
    runCatching { ctx.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
