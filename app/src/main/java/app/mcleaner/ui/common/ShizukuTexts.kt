package app.mcleaner.ui.common

import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import app.mcleaner.core.i18n.tr

/** Apps that could work with Shizuku but have no access to it; empty when there are none. */
fun shizukuSupportText(apps: List<String>): String = if (apps.isEmpty()) "" else tr(
    " С Shizuku умеют работать, но доступа к нему не имеют: ${apps.joinToString()}.",
    " Can work with Shizuku but have no access to it: ${apps.joinToString()}.",
)

fun shizukuUsedText(apps: List<String>): String = tr(
    "Shizuku остаётся из-за приложений, у которых есть к нему доступ: ${apps.joinToString()}.",
    "Shizuku stays because of the apps that have access to it: ${apps.joinToString()}.",
)

/** [apps]: those that have access to Shizuku and lose it. */
@Composable
fun RemoveShizukuDialog(apps: List<String>, onRemove: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr("Удалить Shizuku?", "Remove Shizuku?")) },
        text = {
            Text(
                (if (apps.isEmpty()) "" else tr(
                    "Доступ к Shizuku потеряют: ${apps.joinToString()}. То, что они делают через него, перестанет работать. ",
                    "These lose access to Shizuku: ${apps.joinToString()}. What they do through it stops working. ",
                )) + tr(
                    "MCleaner продолжит работать через root. Если root пропадёт, Shizuku можно снова установить из «Настроек», но запускать его придётся заново через ADB.",
                    "MCleaner keeps working through root. If root is ever gone, Shizuku can be installed again from Settings, but it will have to be started over ADB.",
                ),
            )
        },
        confirmButton = { TextButton(onClick = onRemove, modifier = Modifier.heightIn(min = MinTouch)) { Text(tr("Удалить", "Remove")) } },
        dismissButton = { TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = MinTouch)) { Text(tr("Отмена", "Cancel")) } },
    )
}
