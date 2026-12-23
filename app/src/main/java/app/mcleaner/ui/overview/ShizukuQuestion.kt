package app.mcleaner.ui.overview

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mcleaner.AppContainer
import app.mcleaner.core.access.AccessState
import app.mcleaner.core.access.ShizukuRemoval
import app.mcleaner.core.i18n.tr
import app.mcleaner.ui.common.MinTouch
import app.mcleaner.ui.common.ScreenCard
import kotlinx.coroutines.launch

/** Asked once, after own root is on: whether Shizuku may go by itself. The answer can be changed in «Настройки». */
@Composable
fun ShizukuQuestion(c: AppContainer, access: AccessState) {
    val settings by c.settings.settings.collectAsStateWithLifecycle(null)
    var verdict by remember { mutableStateOf<ShizukuRemoval.Verdict?>(null) }
    val s = settings ?: return
    LaunchedEffect(access, s.removeShizuku) { verdict = if (access.viaRoot && s.removeShizuku == null) c.shizukuRemover.verdict() else null }
    if (!access.viaRoot || !ShizukuRemoval.ask(verdict, s.removeShizuku)) return
    val now = verdict == ShizukuRemoval.Verdict.Allowed
    fun answer(yes: Boolean) = c.appScope.launch {
        c.settings.setRemoveShizuku(yes)
        // Otherwise it goes later by itself.
        if (!c.shizukuFarewell.ifAgreed() && yes && now) Toast.makeText(c.appContext, tr("Не удалось удалить Shizuku", "Could not remove Shizuku"), Toast.LENGTH_LONG).show()
    }
    ScreenCard {
        Text(
            if (now) tr("Удалить Shizuku?", "Remove Shizuku?")
            else tr("Удалить Shizuku автоматически?", "Remove Shizuku automatically?"),
            style = MaterialTheme.typography.titleMedium,
        )
        Text(
            (if (now) tr("MCleaner работает через root, и root пережил перезагрузку магнитолы. ", "MCleaner works through root, and root lasted through a restart of the head unit. ")
            else tr("MCleaner работает через root. Когда root переживёт перезагрузку магнитолы, Shizuku станет не нужен, и MCleaner удалит его сам. ", "MCleaner works through root. Once root has lasted through a restart of the head unit, Shizuku is not needed and MCleaner removes it by itself. ")) +
                tr("Вернуть его можно из «Настроек», но запускать придётся заново через ADB.", "It can be brought back from Settings, but has to be started over ADB again."),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = { answer(true) }, modifier = Modifier.heightIn(min = MinTouch)) {
                Text(if (now) tr("Удалить", "Remove") else tr("Удалить автоматически", "Remove automatically"))
            }
            OutlinedButton(onClick = { answer(false) }, modifier = Modifier.heightIn(min = MinTouch)) { Text(tr("Оставить", "Keep")) }
        }
    }
}
