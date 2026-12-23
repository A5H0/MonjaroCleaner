package app.mcleaner.ui.apps

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import app.mcleaner.core.i18n.tr
import app.mcleaner.core.log.L
import app.mcleaner.data.LogShareServer
import app.mcleaner.domain.DiagReports
import app.mcleaner.ui.common.MinTouch
import app.mcleaner.ui.common.ShareDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A saved «Диагностика» report, readable in place, with the same «На телефон» / «Сохранить…» as in the card. */
@Composable
fun ReportViewer(open: AppsViewModel.OpenReport, labelOf: (String) -> String, onClose: () -> Unit, actions: ReportActions) {
    val r = open.report
    AlertDialog(
        onDismissRequest = onClose,
        modifier = Modifier.fillMaxWidth(0.85f),
        properties = DialogProperties(usePlatformDefaultWidth = false),
        title = { Text(tr("Отчёт: ${labelOf(r.packageName)}, ${r.time}", "Report: ${labelOf(r.packageName)}, ${r.time}")) },
        text = {
            Box(Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState())) {
                SelectionContainer {
                    Text(open.text ?: tr("Не удалось прочитать файл: нет доступа к памяти?", "Could not read the file: no storage access?"), fontSize = 13.sp, fontFamily = FontFamily.Monospace)
                }
            }
        },
        confirmButton = {
            Row {
                TextButton(onClick = { actions.share(r) }, modifier = Modifier.heightIn(min = MinTouch)) { Text(tr("На телефон", "To phone")) }
                TextButton(onClick = { actions.save(r) }, modifier = Modifier.heightIn(min = MinTouch)) { Text(tr("Сохранить…", "Save…")) }
                TextButton(onClick = onClose, modifier = Modifier.heightIn(min = MinTouch)) { Text(tr("Закрыть", "Close")) }
            }
        },
    )
}

/** «На телефон по QR» for one report. */
@Composable
fun ReportShareDialog(report: DiagReports.Report, onClose: () -> Unit) {
    val context = LocalContext.current
    val server = remember(report) { LogShareServer(LogShareServer.file(DiagReports.file(report), tr("MCleaner — отчёт ${report.packageName}", "MCleaner — report: ${report.packageName}")), context.cacheDir) }
    ShareDialog(server, tr("Отчёт на телефон", "Report to phone"), tr("3. Нажмите «Скачать».", "3. Tap «Download»."), onClose)
}

/**
 * «Сохранить…»: the system «save as» screen, then a copy of the report there. Without such a screen on the head unit,
 * says where the report already is.
 */
@Composable
fun rememberReportSaver(): (DiagReports.Report) -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // The report's file name, kept across activity recreation while the system «save as» screen is open.
    var pending by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<String?>(null) }
    val toast = { text: String -> Toast.makeText(context, text, Toast.LENGTH_LONG).show() }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        val r = pending?.let(DiagReports::parse)
        pending = null
        if (uri != null && r == null) toast(tr("Не удалось сохранить: повторите «Сохранить…»", "Could not save: tap «Save…» again"))
        if (uri != null && r != null) scope.launch {
            val ok = try {
                withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uri, "wt")!!.use { out -> DiagReports.file(r).inputStream().use { it.copyTo(out) } }
                }
                true
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                L.w("Diag", "report save failed", e)
                false
            }
            toast(if (ok) tr("Отчёт сохранён", "Report saved") else tr("Не удалось записать файл", "Could not write the file"))
        }
    }
    return { r ->
        pending = r.fileName
        try {
            picker.launch(r.fileName)
        } catch (_: android.content.ActivityNotFoundException) {
            pending = null
            toast(tr("На магнитоле нет окна выбора файла. Отчёт уже лежит здесь: ${DiagReports.file(r).path}", "No file picker on the head unit. The report is already here: ${DiagReports.file(r).path}"))
        }
    }
}
