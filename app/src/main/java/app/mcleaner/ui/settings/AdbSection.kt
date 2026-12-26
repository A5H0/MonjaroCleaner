package app.mcleaner.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mcleaner.core.access.AdbState
import app.mcleaner.core.i18n.tr
import app.mcleaner.ui.common.Badge
import app.mcleaner.ui.common.BadgeKind
import app.mcleaner.ui.common.MinTouch
import app.mcleaner.ui.common.title

/** «Полный режим»: the one connection MCleaner uses. */
@Composable
fun AdbSection(vm: SettingsViewModel, state: AdbState) {
    val busy by vm.adbConnecting.collectAsStateWithLifecycle()
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(tr("Через ADB", "Over ADB"), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        Badge(state.title(), if (state.ready) BadgeKind.GOOD else BadgeKind.WARN)
    }
    Text(AdbText.explain(state, vm.adbProblem), color = MaterialTheme.colorScheme.onSurfaceVariant)
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        val size = Modifier.heightIn(min = MinTouch)
        when (state) {
            AdbState.ROOT, AdbState.SHELL -> OutlinedButton(onClick = vm::checkAdb, enabled = !busy, modifier = size) { Text(tr("Проверить снова", "Check again")) }
            AdbState.OFF, AdbState.CONNECTING -> Button(onClick = vm::connectAdb, enabled = !busy, modifier = size) { Text(tr("Подключить", "Connect")) }
            AdbState.NOT_AUTHORIZED, AdbState.FAILED -> Button(onClick = vm::connectAdb, enabled = !busy, modifier = size) { Text(tr("Попробовать снова", "Try again")) }
        }
        if (busy) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 3.dp)
    }
}

object AdbText {
    fun explain(state: AdbState, problem: String?): String = when (state) {
        AdbState.ROOT -> tr("MCleaner работает через ADB и сам подключается после каждой перезагрузки.", "MCleaner works over ADB and connects by itself after every restart.")
        AdbState.SHELL -> tr(
            "MCleaner работает через ADB. Иконки лаунчера и очистка внутреннего кэша отдельного приложения на этой магнитоле недоступны.",
            "MCleaner works over ADB. Launcher icons and clearing one app's internal cache are not available on this head unit.",
        )
        AdbState.CONNECTING -> tr("Подключаюсь к ADB магнитолы.", "Connecting to the head unit's ADB.")
        AdbState.NOT_AUTHORIZED -> tr(
            "На экране появится окно «Разрешить отладку по USB». Отметьте «Всегда разрешать» и нажмите «Разрешить».",
            "The «Allow USB debugging» window will appear on the screen. Tick «Always allow» and tap «Allow».",
        )
        AdbState.OFF -> tr(
            "ADB на магнитоле выключен. Включите его в MConfig+ или в инженерном меню и нажмите «Подключить».",
            "ADB is off on the head unit. Turn it on in MConfig+ or in the engineering menu, then tap «Connect».",
        )
        AdbState.FAILED -> tr("ADB отвечает, но работать через него не получилось", "ADB answers, but working through it failed") + (problem?.let { ": $it" } ?: "") + "."
    }
}
