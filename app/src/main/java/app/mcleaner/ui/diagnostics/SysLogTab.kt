package app.mcleaner.ui.diagnostics

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mcleaner.core.diag.ServiceState
import app.mcleaner.core.i18n.tr
import app.mcleaner.ui.common.MinTouch

/** «Логи системы»: who fills /data/log, and the switch for the firmware's log writer. */
@Composable
internal fun SysLogTab(tabs: DiagTabsViewModel) {
    val st by tabs.syslog.collectAsStateWithLifecycle()
    val keptOff by tabs.systemLogOff.collectAsStateWithLifecycle()
    var confirmOff by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { tabs.refreshSystemLogState() }
    DiagCard(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().heightIn(min = MinTouch), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(tr("Запись системного журнала в /data/log", "System log recording to /data/log"))
                DiagHint(stateText(st, keptOff))
            }
            Switch(
                // Shows the user's choice; the line under the title says what the service is doing now.
                checked = !keptOff,
                onCheckedChange = { on -> if (on) tabs.setSystemLog(true) else confirmOff = true },
                enabled = !st.busy && (st.service != ServiceState.MISSING || keptOff),
            )
        }
        DiagHint(
            tr(
                "Проверка покажет, сколько занимает журнал, как быстро пишется и кто пишет больше всего, и попробует остановить запись " +
                    "на 2 секунды — затем сразу включит обратно. Результат попадёт и в «Журнал».",
                "The check shows the log's size, write rate and top writers, and tries to stop logging for 2 seconds, then turns it " +
                    "back on at once. The result also goes to the journal.",
            ),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(tabs::checkSystemLog, Modifier.heightIn(min = MinTouch), enabled = !st.busy) {
                Text(if (st.running) tr("Проверяю… (около 15 с)", "Checking… (about 15 s)") else tr("Проверить", "Check"))
            }
            val oldMb = (st.oldPiecesKb ?: 0) / 1024
            if (oldMb > 0 || st.deleting) {
                OutlinedButton({ confirmDelete = true }, Modifier.heightIn(min = MinTouch), enabled = !st.busy) {
                    Text(if (st.deleting) tr("Удаляю…", "Deleting…") else tr("Удалить старые файлы журнала ($oldMb МБ)", "Delete old log files ($oldMb MB)"))
                }
            }
            st.deleteResult?.let { Text(it) }
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            st.lines?.forEach { Text(it) }
        }
    }

    if (confirmDelete) {
        val oldMb = (st.oldPiecesKb ?: 0) / 1024
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(tr("Удалить старые файлы журнала?", "Delete old log files?")) },
            text = {
                Text(
                    tr(
                        "Будут удалены прошлые части журнала прошивки в /data/log — около $oldMb МБ. Текущий файл журнала и log_top останутся.\n\n" +
                            "Это нельзя отменить: ни вы, ни дилер больше не сможете посмотреть, что происходило в прошлых поездках. " +
                            "Если сейчас разбираетесь с неисправностью у дилера — не удаляйте.",
                        "Past parts of the firmware log in /data/log will be deleted — about $oldMb MB. The current log file and log_top stay.\n\n" +
                            "This cannot be undone: neither you nor the dealer will be able to see what happened on past drives. " +
                            "If a dealer is looking into a fault right now, do not delete.",
                    ),
                )
            },
            confirmButton = {
                TextButton({ confirmDelete = false; tabs.deleteOldLogs() }) {
                    Text(tr("Удалить", "Delete"), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton({ confirmDelete = false }) { Text(tr("Отмена", "Cancel")) } },
        )
    }

    if (confirmOff) {
        AlertDialog(
            onDismissRequest = { confirmOff = false },
            title = { Text(tr("Выключить запись журнала?", "Turn off log recording?")) },
            text = {
                Text(
                    tr(
                        "Это вмешательство в работу прошивки — на ваш страх и риск.\n\n" +
                            "• Журнал нужен ECARX и дилеру, чтобы разбирать неисправности магнитолы. Без него сбой, случившийся " +
                            "в поездке, потом не разобрать.\n" +
                            "• Как прошивка поведёт себя без этой службы, заранее неизвестно. Если появятся странности " +
                            "(зависания, пропадание функций) — включите запись обратно.\n" +
                            "• Перед визитом к дилеру или обновлением прошивки включите запись.\n\n" +
                            "Уже записанные файлы останутся. После выключения MCleaner будет останавливать запись после каждого " +
                            "запуска магнитолы, пока вы не включите её снова здесь.",
                        "This interferes with the firmware — at your own risk.\n\n" +
                            "• ECARX and the dealer need this log to diagnose the head unit. Without it a fault during a drive " +
                            "cannot be traced later.\n" +
                            "• How the firmware behaves without this service is not known in advance. If anything odd happens " +
                            "(freezes, missing features), turn recording back on.\n" +
                            "• Turn it back on before a dealer visit or a firmware update.\n\n" +
                            "Files already written stay. Once off, MCleaner stops recording after every start of the unit until " +
                            "you turn it on here again.",
                    ),
                )
            },
            confirmButton = {
                TextButton({ confirmOff = false; tabs.setSystemLog(false) }) {
                    Text(tr("Выключить", "Turn off"), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton({ confirmOff = false }) { Text(tr("Отмена", "Cancel")) } },
        )
    }
}

private fun stateText(st: SysLogTabState, keptOff: Boolean): String {
    val now = when (st.service) {
        null -> tr("Проверяю…", "Checking…")
        ServiceState.RUNNING -> tr("Сейчас пишет: постоянно, около 1 ГБ по кругу", "Writing now: all the time, about 1 GB in a loop")
        ServiceState.STOPPED -> tr("Сейчас не пишет", "Not writing now")
        ServiceState.CHANGING -> tr("Сейчас останавливается или запускается", "Stopping or starting now")
        ServiceState.MISSING -> tr("Службы записи на этой магнитоле нет", "No log writer service on this unit")
        ServiceState.UNKNOWN -> tr("Не удалось узнать состояние — нужен полный режим", "Could not read the state — the full mode is needed")
    }
    val choice = when {
        st.switching -> tr("Переключаю…", "Switching…")
        keptOff -> tr("Выключена: MCleaner останавливает её после каждого запуска магнитолы", "Off: MCleaner stops it after every start of the unit")
        st.service == ServiceState.STOPPED -> tr("Остановлена до перезапуска магнитолы", "Stopped until the unit restarts")
        else -> null
    }
    return listOfNotNull(choice, now).joinToString(". ")
}
