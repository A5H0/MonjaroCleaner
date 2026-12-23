package app.mcleaner.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mcleaner.core.access.AccessState
import app.mcleaner.core.access.RootState
import app.mcleaner.core.access.ShizukuRemoval
import app.mcleaner.core.i18n.tr
import app.mcleaner.privileged.ShizukuState
import app.mcleaner.ui.common.Badge
import app.mcleaner.ui.common.BadgeKind
import app.mcleaner.ui.common.MinTouch

/** «Полный режим» → «Через root»: shown only where the unit has root. */
@Composable
fun RootSection(vm: SettingsViewModel, access: AccessState, enabled: Boolean, shizukuAutostart: Boolean, autoRemove: Boolean) {
    val root = access.root
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(tr("Через root", "Through root"), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        Badge(
            when (root) {
                RootState.READY -> tr("Включён", "On")
                RootState.CONNECTING -> tr("Подключаюсь…", "Connecting…")
                RootState.DENIED -> tr("Не разрешён", "Not allowed")
                RootState.FAILED -> tr("Не работает", "Does not work")
                RootState.OFF -> tr("Выключен", "Off")
                RootState.NO_SU -> tr("Не найден", "Not found")
            },
            if (root == RootState.READY) BadgeKind.GOOD else BadgeKind.WARN,
        )
    }
    Text(
        when (root) {
            RootState.READY -> tr("MCleaner работает со своим root и после перезагрузки подключается сам. Shizuku ему не нужен.", "MCleaner uses its own root and connects by itself after a restart. It does not need Shizuku.")
            RootState.CONNECTING -> tr("Если появился запрос на root-доступ, разрешите его для MCleaner.", "If a root access request appears, allow it for MCleaner.")
            RootState.DENIED -> tr("Менеджер root не дал доступ. Разрешите его для MCleaner в менеджере root и попробуйте снова или используйте Shizuku.", "The root manager did not give access. Allow it for MCleaner in the root manager and try again, or use Shizuku.")
            RootState.FAILED -> tr("Доступ есть, но работать через него не получилось", "Access was given, but it does not work") +
                (vm.rootProblem?.let { ": $it" } ?: "") + tr(". Пока можно использовать Shizuku.", ". Shizuku can be used meanwhile.")
            RootState.NO_SU -> tr("Менеджера root на магнитоле больше нет. Так бывает после обновления прошивки. Используйте Shizuku.", "The root manager is no longer on the head unit. This happens after a firmware update. Use Shizuku.")
            RootState.OFF -> tr("На магнитоле есть root. С ним Shizuku не нужен: MCleaner сам подключается после каждой перезагрузки. Менеджер root один раз спросит разрешение.", "The head unit has root. With it Shizuku is not needed: MCleaner connects by itself after every restart. The root manager asks for permission once.")
        },
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        if (root != RootState.READY && root != RootState.NO_SU) {
            Button(onClick = vm::enableRoot, enabled = root != RootState.CONNECTING, modifier = Modifier.heightIn(min = MinTouch)) {
                Text(if (root == RootState.DENIED || root == RootState.FAILED) tr("Попробовать снова", "Try again") else tr("Включить root", "Turn on root"))
            }
        }
        if (enabled) OutlinedButton(onClick = vm::disableRoot, modifier = Modifier.heightIn(min = MinTouch)) { Text(tr("Не использовать root", "Do not use root")) }
        if (root == RootState.CONNECTING) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 3.dp)
    }
    if (root == RootState.READY) RemoveShizukuRow(vm, access, shizukuAutostart, autoRemove)
}

@Composable
private fun RemoveShizukuRow(vm: SettingsViewModel, access: AccessState, autostart: Boolean, autoRemove: Boolean) {
    val verdict by vm.removal.collectAsStateWithLifecycle()
    val removing by vm.removing.collectAsStateWithLifecycle()
    var asking by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(access) { vm.checkRemoval() }
    val text = when (val v = verdict) {
        null, ShizukuRemoval.Verdict.NotInstalled, ShizukuRemoval.Verdict.NoRoot -> return
        ShizukuRemoval.Verdict.Allowed -> tr("Shizuku больше не нужен ни MCleaner, ни другим приложениям.", "Neither MCleaner nor any other app needs Shizuku any more.")
        ShizukuRemoval.Verdict.WaitForRestart -> tr("После перезагрузки магнитолы, когда станет ясно, что root остаётся. Если Shizuku понадобится другому приложению, MCleaner его не тронет.", "After the head unit restarts, once it is clear that root stays. If another app needs Shizuku, MCleaner leaves it alone.")
        is ShizukuRemoval.Verdict.UsedBy -> tr("Shizuku остаётся: он нужен приложениям ${v.apps.joinToString()}.", "Shizuku stays: ${v.apps.joinToString()} need it.")
        ShizukuRemoval.Verdict.Unknown -> tr("Не удалось проверить, нужен ли Shizuku другим приложениям, поэтому он остаётся.", "Could not check whether other apps need Shizuku, so it stays.")
    }
    if (verdict == ShizukuRemoval.Verdict.WaitForRestart) {
        SwitchRow(tr("Удалить Shizuku автоматически", "Remove Shizuku automatically"), text, autoRemove, vm::setAutoRemoveShizuku)
        return
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, modifier = Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (verdict == ShizukuRemoval.Verdict.Allowed) {
            OutlinedButton(onClick = { asking = true }, enabled = !removing, modifier = Modifier.heightIn(min = MinTouch)) { Text(tr("Удалить Shizuku", "Remove Shizuku")) }
        }
    }
    // Agreed to earlier: it must be possible to change one's mind in every state.
    if (autoRemove) {
        SwitchRow(
            tr("Удалить Shizuku автоматически", "Remove Shizuku automatically"),
            tr("MCleaner удалит Shizuku сам, как только он не будет нужен.", "MCleaner removes Shizuku by itself as soon as it is not needed."),
            true, vm::setAutoRemoveShizuku,
        )
    }
    // Others live on it, so it must still be possible to start it from here.
    if (verdict is ShizukuRemoval.Verdict.UsedBy) ShizukuAutostartRows(vm, autostart, access.shizuku == ShizukuState.READY)
    if (asking) {
        AlertDialog(
            onDismissRequest = { asking = false },
            title = { Text(tr("Удалить Shizuku?", "Remove Shizuku?")) },
            text = {
                Text(
                    tr(
                        "MCleaner продолжит работать через root. Если root пропадёт, Shizuku можно снова установить отсюда, но запускать его придётся заново через ADB.",
                        "MCleaner keeps working through root. If root is ever gone, Shizuku can be installed from here again, but it will have to be started over ADB.",
                    ),
                )
            },
            confirmButton = {
                TextButton(onClick = { asking = false; vm.removeShizuku() }, modifier = Modifier.heightIn(min = MinTouch)) { Text(tr("Удалить", "Remove")) }
            },
            dismissButton = {
                TextButton(onClick = { asking = false }, modifier = Modifier.heightIn(min = MinTouch)) { Text(tr("Отмена", "Cancel")) }
            },
        )
    }
}
