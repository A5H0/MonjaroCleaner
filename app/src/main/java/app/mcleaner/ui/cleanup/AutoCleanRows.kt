package app.mcleaner.ui.cleanup

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.mcleaner.core.i18n.tr
import app.mcleaner.core.junk.AutoCleanFrequency
import app.mcleaner.data.Settings
import app.mcleaner.ui.common.Formatters
import app.mcleaner.ui.common.MinTouch
import app.mcleaner.ui.theme.Palette

/** The automatic cleanup: how often, whether system logs go too, and how the last run went. */
@Composable
fun AutoCleanRows(s: Settings, full: Boolean, onFrequency: (AutoCleanFrequency) -> Unit, onSystemLogs: (Boolean) -> Unit) {
    val on = s.autoClean != AutoCleanFrequency.OFF
    Text(
        tr(
            "Логи, временные файлы, миниатюры и пустые папки старше суток. APK, корзины, остатки приложений, белый список и приложения машины не трогаем. " +
                "Не раньше чем через 10 минут после включения магнитолы, нужен полный режим.",
            "Logs, temporary files, thumbnails and empty folders older than a day. APKs, trash, app leftovers, the whitelist and car apps are left alone. " +
                "Not earlier than 10 minutes after the head unit starts, needs the full mode.",
        ),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        AutoCleanFrequency.entries.forEach { f ->
            FilterChip(
                selected = s.autoClean == f,
                onClick = { if (s.autoClean != f) onFrequency(f) },
                label = { Text(f.label) },
                modifier = Modifier.heightIn(min = MinTouch),
            )
        }
    }
    if (on) {
        Row(
            Modifier.fillMaxWidth().clickable { onSystemLogs(!s.autoCleanSystemLogs) }.heightIn(min = MinTouch),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                Text(tr("И старые логи системы", "Old system logs too"))
                Text(
                    tr(
                        "Журналы прошивки, отчёты о зависаниях и падениях старше суток. Вернуть их нельзя: выключите перед визитом к дилеру.",
                        "Firmware logs, freeze and crash reports older than a day. They cannot be restored: turn this off before a dealer visit.",
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(checked = s.autoCleanSystemLogs, onCheckedChange = onSystemLogs)
        }
        if (!full) Text(tr("Сейчас полный режим не активен — очистка подождёт.", "The full mode is not active now — the cleanup will wait."), color = Palette.Warn)
    }
    val last = s.lastAutoClean
    if (last != null) {
        Text(
            tr("Последняя автоочистка: ", "Last automatic cleanup: ") + Formatters.dateTime(last.timeMs) + " — " + last.text(Formatters::size),
            color = if (last.error != null) Palette.Warn else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    } else if (on) {
        Text(tr("Последняя автоочистка: ещё не было", "Last automatic cleanup: none yet"), color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
