package app.mcleaner.domain

import app.mcleaner.core.diag.CleanResult
import app.mcleaner.core.diag.LoggerStatus
import app.mcleaner.core.diag.ServiceState
import app.mcleaner.core.diag.StopTest
import app.mcleaner.core.diag.SystemLogger
import app.mcleaner.core.diag.Writer
import app.mcleaner.core.i18n.tr
import app.mcleaner.core.log.L
import app.mcleaner.privileged.Privileged
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.math.roundToLong

/**
 * «Диагностика» → «Логи системы»: looks at the firmware's `logcat_sdcard` writer, measures how fast it writes
 * and tests whether shell can stop it, starting it again at once. Every finding also goes to the journal.
 */
class SystemLoggerCheck(
    private val privileged: Privileged,
    private val wait: suspend (Long) -> Unit = { delay(it) },
    /** The user's «запись выключена»: read fresh each time, the check and the worker must not undo it. */
    private val keepOffWanted: suspend () -> Boolean = { false },
) {
    data class Report(
        val status: LoggerStatus,
        val rateKbPerSec: Double?,
        val stopTest: StopTest?,
        val writers: List<Writer> = emptyList(),
        val parsedLines: Int = 0,
    )

    /** One logger command sequence at a time: the switch must not land in the middle of the stop test. */
    private val lock = Mutex()

    suspend fun run(measureSeconds: Int = MEASURE_SECONDS): Report = lock.withLock {
        val first = SystemLogger.parseStatus(statusOut())
        L.i(TAG, "status: $first")
        wait(measureSeconds * 1000L)
        val second = SystemLogger.parseStatus(statusOut())
        val rate = SystemLogger.writeRateKbPerSec(first, second, measureSeconds.toDouble())
        L.i(TAG, "write rate over ${measureSeconds}s: ${rate?.let { "%.1f KB/s".format(it) } ?: "unknown"}")
        var test: StopTest? = null
        if (second.service == "running" && !keepOffWanted()) {
            test = SystemLogger.parseStopTest(privileged.exec(SystemLogger.STOP_TEST_COMMAND).out)
            L.i(TAG, "stop test: $test")
            if (!test.restored) {
                val again = SystemLogger.parseStopTest(privileged.exec(SystemLogger.START_COMMAND).out)
                test = test.copy(afterStart = again.afterStart)
                L.w(TAG, "service not back after the test, started again: ${again.afterStart}")
            }
        }
        val tail = privileged.exec(SystemLogger.TAIL_FOR_COUNT_COMMAND).out
        val report = Report(second, rate, test, SystemLogger.topWriters(tail), SystemLogger.parsedLines(tail))
        summary(report).forEach { L.i(TAG, it) }
        report
    }

    /** Every command ends in «; true», so a failure here means Shizuku or the binder, not «no service». */
    private suspend fun statusOut(): String {
        val r = privileged.exec(SystemLogger.STATUS_COMMAND)
        check(r.ok) { r.out }
        return r.out
    }

    /** Folder and service as the tab shows them; null when the command failed (no Shizuku). */
    suspend fun status(): LoggerStatus? {
        val r = privileged.exec(SystemLogger.STATUS_COMMAND)
        return if (r.ok) SystemLogger.parseStatus(r.out) else null
    }

    /** «Удалить старые файлы журнала»: never throws; [CleanResult.code] says whether the command ran. */
    suspend fun deleteOldPieces(): CleanResult = lock.withLock {
        val r = privileged.exec(SystemLogger.CLEAN_COMMAND)
        val result = SystemLogger.parseClean(r.code, r.out)
        if (r.ok) {
            L.i(TAG, "old log pieces deleted by the user: freed ${result.freedKb} KB, left ${result.leftKb} KB")
        } else {
            L.w(TAG, "old log pieces delete failed, code ${r.code}: ${r.out.take(300)}")
        }
        result.errors.take(5).forEach { L.w(TAG, it) }
        result
    }

    suspend fun state(): ServiceState {
        val r = privileged.exec(SystemLogger.STATUS_COMMAND)
        return if (!r.ok) ServiceState.UNKNOWN else SystemLogger.stateOf(SystemLogger.parseStatus(r.out).service)
    }

    /** Waits up to [SETTLE_TRIES] s while the service is still stopping or starting. */
    suspend fun setLogging(on: Boolean): ServiceState = lock.withLock {
        val r = privileged.exec(SystemLogger.switchCommand(on))
        var state = if (!r.ok) ServiceState.UNKNOWN else SystemLogger.stateOf(SystemLogger.parseState(r.out))
        repeat(SETTLE_TRIES) {
            if (state != ServiceState.CHANGING) return@repeat
            wait(1000)
            state = state()
        }
        L.i(TAG, "logging ${if (on) "on" else "off"} by the user: now $state")
        state
    }

    /** After a start of the unit with «запись выключена»: the firmware started the service again, so stop it. */
    suspend fun keepOff(): Boolean = lock.withLock {
        if (!keepOffWanted() || state() != ServiceState.RUNNING) return@withLock false
        val now = SystemLogger.parseState(privileged.exec(SystemLogger.switchCommand(on = false)).out)
        L.i(TAG, "kept off after start: now $now")
        true
    }

    companion object {
        const val TAG = "SysLog"

        private fun size(kb: Long): String =
            if (kb < 1024) tr("$kb КБ", "$kb KB") else tr("${(kb / 1024.0).roundToLong()} МБ", "${(kb / 1024.0).roundToLong()} MB")

        fun cleanText(r: CleanResult): String = when {
            r.code == app.mcleaner.privileged.ShellRunner.TIMEOUT ->
                tr("Не успело за 60 с — часть файлов могла удалиться. Обновите вкладку", "Timed out after 60 s — some files may be gone. Reopen the tab")
            r.code != 0 -> tr("Удалить не удалось — нужен полный режим", "Could not delete — the full mode is needed")
            r.freedKb == null -> tr("Удалено", "Deleted")
            (r.leftKb ?: 0) > 0 -> tr(
                "Освобождено ${size(r.freedKb)}. Часть файлов удалить не удалось, осталось ${size(r.leftKb!!)}",
                "Freed ${size(r.freedKb)}. Some files could not be deleted, ${size(r.leftKb!!)} left",
            )
            else -> tr("Освобождено ${size(r.freedKb)}", "Freed ${size(r.freedKb)}")
        }
        const val MEASURE_SECONDS = 10
        const val SETTLE_TRIES = 5

        fun summary(r: Report): List<String> {
            val s = r.status
            val out = mutableListOf<String>()
            out += "SELinux: " + (s.selinux ?: tr("неизвестно", "unknown"))
            out += when (s.service) {
                null -> tr("Службы записи ${SystemLogger.SERVICE} нет", "No ${SystemLogger.SERVICE} service")
                "running" -> tr("Служба записи ${SystemLogger.SERVICE} работает", "${SystemLogger.SERVICE} is running")
                else -> tr("Служба записи ${SystemLogger.SERVICE}: ${s.service}", "${SystemLogger.SERVICE}: ${s.service}")
            }
            s.enabledProp?.let { out += "persist.service.logcat.enable = $it" }
            out += if (s.folderKb == null) {
                tr("${SystemLogger.FOLDER}: нет доступа или папки нет", "${SystemLogger.FOLDER}: no access or missing")
            } else {
                tr(
                    "${SystemLogger.FOLDER}: ${(s.folderKb / 1024.0).roundToLong()} МБ, файлов: ${s.files ?: 0}",
                    "${SystemLogger.FOLDER}: ${(s.folderKb / 1024.0).roundToLong()} MB, ${s.files ?: 0} files",
                )
            }
            r.rateKbPerSec?.let {
                out += tr(
                    "Пишет ${it.roundToLong()} КБ/с (≈ ${(it * 3600 / 1024).roundToLong()} МБ в час)",
                    "Writes ${it.roundToLong()} KB/s (≈ ${(it * 3600 / 1024).roundToLong()} MB per hour)",
                )
            } ?: run { if (s.service == "running") out += tr("Скорость записи измерить не удалось", "Could not measure the write rate") }
            r.stopTest?.let { t ->
                out += if (t.canStop) {
                    tr("Служба останавливается по команде MCleaner", "MCleaner can stop the service")
                } else {
                    tr("Остановить службу не удалось (${t.afterStop ?: "?"})", "Could not stop the service (${t.afterStop ?: "?"})")
                }
                out += if (t.restored) {
                    tr("Запись снова включена", "Logging is back on")
                } else {
                    tr("Запись не включилась снова (${t.afterStart ?: "?"}) — включится после перезапуска магнитолы", "Logging did not come back (${t.afterStart ?: "?"}) — it returns after a restart")
                }
            }
            if (r.parsedLines > 0) {
                out += tr("Кто пишет больше всего (из последних ${r.parsedLines} строк):", "Top writers (of the last ${r.parsedLines} lines):")
                r.writers.forEach { w ->
                    val pct = (w.lines * 100.0 / r.parsedLines).roundToLong()
                    out += tr("  ${w.tag} — ${w.lines} ($pct%), предупреждений и ошибок ${w.problems}", "  ${w.tag} — ${w.lines} ($pct%), warnings and errors ${w.problems}")
                }
            } else if (s.folderKb != null) {
                out += tr("Последние строки журнала разобрать не удалось — они есть в выгрузке «Журнала»", "Could not parse the last log lines — they are in the journal export")
            }
            return out
        }
    }
}
