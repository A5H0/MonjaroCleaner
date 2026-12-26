package app.mcleaner.ui.journal

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.mcleaner.MCleanerApp
import app.mcleaner.core.i18n.tr
import app.mcleaner.core.log.L
import app.mcleaner.data.LogShareServer
import app.mcleaner.ui.common.Formatters
import app.mcleaner.ui.common.MinTouch
import app.mcleaner.ui.common.container
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** «Журнал»: what MCleaner did, and ways to get it off the head unit (phone by QR, file, folder). */
@Composable
fun JournalScreen() {
    val c = container()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val sink = (context.applicationContext as MCleanerApp).logSink
    // Counted off the main thread in reloadTail(): it lists and stats the journal files.
    var size by remember { mutableLongStateOf(0L) }
    var confirmClear by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var tail by remember { mutableStateOf("") }
    var sharing by remember { mutableStateOf(false) }

    fun toast(text: String) = Toast.makeText(context, text, Toast.LENGTH_LONG).show()
    fun reloadTail() = scope.launch {
        sink.flush()
        size = withContext(Dispatchers.IO) { sink.totalBytes() }
        tail = withContext(Dispatchers.IO) {
            runCatching { sink.files().lastOrNull()?.readLines()?.takeLast(TAIL_LINES)?.reversed()?.joinToString("\n") }.getOrNull().orEmpty()
        }
    }
    fun saveToFolder() = scope.launch {
        busy = true
        val path = c.logExporter.writeToFolder()
        busy = false
        toast(path?.let { tr("Журнал сохранён: $it", "Journal saved: $it") } ?: tr("Нет доступа к памяти: включите полный режим", "No storage access: enable full mode"))
    }
    val picker = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/zip"),
    ) { uri ->
        if (uri != null) scope.launch {
            busy = true
            val ok = try {
                withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uri, "wt")!!.use { c.logExporter.writeZip(it) }
                }
                true
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                L.w("Export", "write to picked file failed", e)
                false
            } finally {
                busy = false
            }
            toast(if (ok) tr("Журнал сохранён", "Journal saved") else tr("Не удалось записать файл", "Could not write the file"))
        }
    }
    LaunchedEffect(Unit) { reloadTail() }
    if (confirmClear) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text(tr("Очистить журнал?", "Clear the journal?")) },
            text = { Text(tr("Все записи MCleaner будут удалены. Если нужен разбор проблемы, сначала выгрузите журнал.", "All MCleaner entries will be deleted. If a problem needs looking into, export the journal first.")) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmClear = false
                        scope.launch {
                            withContext(Dispatchers.IO) { sink.clear() }
                            L.i("Export", "journal cleared by user")
                            reloadTail()
                        }
                    },
                    modifier = Modifier.heightIn(min = MinTouch),
                ) { Text(tr("Очистить", "Clear")) }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }, modifier = Modifier.heightIn(min = MinTouch)) { Text(tr("Отмена", "Cancel")) }
            },
        )
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Card {
            Text(tr("Журнал", "Journal"), style = MaterialTheme.typography.titleMedium)
            Text(
                tr(
                    "MCleaner записывает, что делает и с каким результатом: команды, ускорения, обслуживание, обновления, подключение к ADB, ошибки и падения. Хранится до 8 МБ, старое удаляется. Сейчас: ${journalSize(size)}.\n" +
                        "Для разбора проблемы выгрузите архив: в нём журнал, сводка об устройстве и настройках, а в полном режиме — ещё системный журнал, память и накопитель.",
                    "MCleaner records what it does and with what result: commands, boosts, maintenance, updates, the ADB connection, errors and crashes. Up to 8 MB is kept, old entries are removed. Now: ${journalSize(size)}.\n" +
                        "To analyse a problem, export the archive: the journal, a device and settings summary and, in the full mode, the system log, memory and storage.",
                ),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = { sharing = true }, enabled = !busy, modifier = Modifier.heightIn(min = MinTouch)) { Text(tr("На телефон по QR", "To phone via QR")) }
                OutlinedButton(
                    onClick = {
                        try {
                            picker.launch(c.logExporter.fileName())
                        } catch (_: android.content.ActivityNotFoundException) {
                            saveToFolder()
                        }
                    },
                    enabled = !busy,
                    modifier = Modifier.heightIn(min = MinTouch),
                ) { Text(if (busy) tr("Сохраняю…", "Saving…") else tr("Сохранить в файл…", "Save to file…")) }
                OutlinedButton(onClick = { saveToFolder() }, enabled = !busy, modifier = Modifier.heightIn(min = MinTouch)) { Text(tr("В папку MCleaner", "To MCleaner folder")) }
                TextButton(
                    onClick = { confirmClear = true },
                    enabled = !busy,
                    modifier = Modifier.heightIn(min = MinTouch),
                ) { Text(tr("Очистить", "Clear")) }
            }
        }
        Card {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(tr("Последние записи (новые сверху)", "Latest entries (newest first)"), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                TextButton(onClick = { reloadTail() }, modifier = Modifier.heightIn(min = MinTouch)) { Text(tr("Обновить", "Refresh")) }
            }
            Text(
                tail.ifEmpty { tr("Пусто", "Empty") },
                fontFamily = FontFamily.Monospace,
                fontSize = 12.sp,
                softWrap = false,
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            )
        }
    }

    if (sharing) {
        app.mcleaner.ui.common.ShareDialog(
            LogShareServer(c.logExporter, context.cacheDir),
            tr("Журнал на телефон", "Journal to phone"),
            tr("3. Нажмите «Скачать журнал».", "3. Tap «Download journal»."),
        ) { sharing = false }
    }
}


@Composable
private fun Card(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surface).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        content = content,
    )
}

private const val TAIL_LINES = 150

private fun journalSize(b: Long): String = if (b < 1024 * 1024) tr("${b / 1024} КБ", "${b / 1024} KB") else Formatters.bytes(b)
