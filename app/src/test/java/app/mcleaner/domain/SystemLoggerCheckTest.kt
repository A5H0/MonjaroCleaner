package app.mcleaner.domain

import app.mcleaner.core.diag.CleanResult
import app.mcleaner.core.diag.ServiceState
import app.mcleaner.core.diag.SystemLogger
import kotlinx.coroutines.launch
import app.mcleaner.core.model.ShellResult
import app.mcleaner.privileged.Privileged
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SystemLoggerCheckTest {
    /** Answers each command with its next queued output; the last one repeats. */
    private class Shell(private val outs: Map<String, List<String>>, private val failing: Set<String> = emptySet()) : Privileged {
        val calls = mutableListOf<String>()
        override val isAvailable = true
        override suspend fun deleteCache(packageName: String, userId: Int) = false
        override suspend fun exec(command: String): ShellResult {
            val n = calls.count { it == command }
            calls += command
            if (command in failing) return ShellResult(-1, "Shizuku unavailable")
            val list = outs[command] ?: return ShellResult(0, "")
            return ShellResult(0, list[minOf(n, list.size - 1)])
        }
    }

    private fun status(service: String, bytes: Long) =
        "selinux=Permissive\nservice=$service\nenable=1\nkb=1015572\nfiles=102\nnewest=a.log\nbytes=$bytes\n"

    @Test
    fun `measures the write rate and tests that the service stops and comes back`() = runTest {
        val shell = Shell(
            mapOf(
                SystemLogger.STATUS_COMMAND to listOf(status("running", 1_000_000), status("running", 2_536_000)),
                SystemLogger.STOP_TEST_COMMAND to listOf("after_stop=stopped\nafter_start=running\n"),
                SystemLogger.TAIL_FOR_COUNT_COMMAND to listOf("12-17 18:22:01.123  1451  1451 E CarService: x\n"),
            ),
        )
        val r = SystemLoggerCheck(shell, wait = {}).run(measureSeconds = 10)
        assertEquals(listOf(app.mcleaner.core.diag.Writer("CarService", 1, 1)), r.writers)
        assertEquals("running", r.status.service)
        assertEquals(150.0, r.rateKbPerSec!!, 0.01)
        assertTrue(r.stopTest!!.canStop)
        assertTrue(r.stopTest!!.restored)
        assertFalse("nothing to restart", shell.calls.contains(SystemLogger.START_COMMAND))
    }

    @Test
    fun `starts the service again when the test left it stopped`() = runTest {
        val shell = Shell(
            mapOf(
                SystemLogger.STATUS_COMMAND to listOf(status("running", 1)),
                SystemLogger.STOP_TEST_COMMAND to listOf("after_stop=stopped\nafter_start=stopped\n"),
                SystemLogger.START_COMMAND to listOf("after_start=running\n"),
            ),
        )
        val r = SystemLoggerCheck(shell, wait = {}).run(measureSeconds = 10)
        assertTrue(shell.calls.contains(SystemLogger.START_COMMAND))
        assertTrue("restored by the second start", r.stopTest!!.restored)
    }

    @Test
    fun `no stop test when the service is missing or not running`() = runTest {
        for (service in listOf("", "stopped")) {
            val shell = Shell(mapOf(SystemLogger.STATUS_COMMAND to listOf(status(service, 1))))
            val r = SystemLoggerCheck(shell, wait = {}).run(measureSeconds = 10)
            assertNull(r.stopTest)
            assertFalse(shell.calls.contains(SystemLogger.STOP_TEST_COMMAND))
        }
    }

    @Test
    fun `switching logging off and on runs the command and returns the new state`() = runTest {
        val shell = Shell(
            mapOf(
                SystemLogger.switchCommand(on = false) to listOf("state=stopped\n"),
                SystemLogger.switchCommand(on = true) to listOf("state=running\n"),
            ),
        )
        val check = SystemLoggerCheck(shell, wait = {})
        assertEquals(ServiceState.STOPPED, check.setLogging(on = false))
        assertEquals(ServiceState.RUNNING, check.setLogging(on = true))
        assertEquals(listOf(SystemLogger.switchCommand(false), SystemLogger.switchCommand(true)), shell.calls)
    }

    @Test
    fun `keeping logging off stops a running service and leaves a stopped one alone`() = runTest {
        val running = Shell(mapOf(SystemLogger.STATUS_COMMAND to listOf(status("running", 1)), SystemLogger.switchCommand(false) to listOf("state=stopped\n")))
        assertTrue(SystemLoggerCheck(running, wait = {}, keepOffWanted = { true }).keepOff())
        assertTrue(running.calls.contains(SystemLogger.switchCommand(false)))
        val stopped = Shell(mapOf(SystemLogger.STATUS_COMMAND to listOf(status("stopped", 1))))
        assertFalse(SystemLoggerCheck(stopped, wait = {}, keepOffWanted = { true }).keepOff())
        assertFalse(stopped.calls.contains(SystemLogger.switchCommand(false)))
    }

    @Test
    fun `no stop test while the user keeps logging off, so the check never turns it back on`() = runTest {
        val shell = Shell(mapOf(SystemLogger.STATUS_COMMAND to listOf(status("running", 1))))
        val r = SystemLoggerCheck(shell, wait = {}, keepOffWanted = { true }).run(measureSeconds = 10)
        assertNull(r.stopTest)
        assertFalse(shell.calls.contains(SystemLogger.STOP_TEST_COMMAND))
        assertFalse(shell.calls.contains(SystemLogger.START_COMMAND))
    }

    @Test
    fun `state tells a failed command from a missing service`() = runTest {
        suspend fun stateOf(shell: Shell) = SystemLoggerCheck(shell, wait = {}).state()
        assertEquals(ServiceState.RUNNING, stateOf(Shell(mapOf(SystemLogger.STATUS_COMMAND to listOf(status("running", 1))))))
        assertEquals(ServiceState.STOPPED, stateOf(Shell(mapOf(SystemLogger.STATUS_COMMAND to listOf(status("stopped", 1))))))
        assertEquals(ServiceState.CHANGING, stateOf(Shell(mapOf(SystemLogger.STATUS_COMMAND to listOf(status("stopping", 1))))))
        assertEquals(ServiceState.MISSING, stateOf(Shell(mapOf(SystemLogger.STATUS_COMMAND to listOf(status("", 1))))))
        assertEquals(ServiceState.UNKNOWN, stateOf(Shell(emptyMap(), failing = setOf(SystemLogger.STATUS_COMMAND))))
    }

    @Test
    fun `switching waits while the service is still stopping`() = runTest {
        val shell = Shell(
            mapOf(
                SystemLogger.switchCommand(on = false) to listOf("state=stopping\n"),
                SystemLogger.STATUS_COMMAND to listOf(status("stopping", 1), status("stopped", 1)),
            ),
        )
        assertEquals(ServiceState.STOPPED, SystemLoggerCheck(shell, wait = {}).setLogging(on = false))
    }

    @Test
    fun `a failed switch command reads as unknown, not as stopped`() = runTest {
        val shell = Shell(emptyMap(), failing = setOf(SystemLogger.switchCommand(on = false)))
        assertEquals(ServiceState.UNKNOWN, SystemLoggerCheck(shell, wait = {}).setLogging(on = false))
    }

    @Test
    fun `keeping off asks again whether the user still wants it off`() = runTest {
        val shell = Shell(mapOf(SystemLogger.STATUS_COMMAND to listOf(status("running", 1))))
        assertFalse(SystemLoggerCheck(shell, wait = {}, keepOffWanted = { false }).keepOff())
        assertFalse(shell.calls.contains(SystemLogger.switchCommand(on = false)))
    }

    @Test
    fun `the switch waits for a running check instead of racing its stop test`() = runTest {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val shell = Shell(
            mapOf(
                SystemLogger.STATUS_COMMAND to listOf(status("running", 1)),
                SystemLogger.STOP_TEST_COMMAND to listOf("after_stop=stopped\nafter_start=running\n"),
                SystemLogger.switchCommand(on = false) to listOf("state=stopped\n"),
            ),
        )
        val check = SystemLoggerCheck(shell, wait = { gate.await() })
        val running = launch { check.run(measureSeconds = 10) }
        testScheduler.runCurrent()
        val switching = launch { check.setLogging(on = false) }
        testScheduler.runCurrent()
        assertFalse("switch ran in the middle of the check", shell.calls.contains(SystemLogger.switchCommand(on = false)))
        gate.complete(Unit)
        running.join()
        switching.join()
        assertTrue(shell.calls.indexOf(SystemLogger.STOP_TEST_COMMAND) < shell.calls.indexOf(SystemLogger.switchCommand(on = false)))
    }

    @Test
    fun `a check without Shizuku fails instead of reporting that there is no service`() = runTest {
        val shell = Shell(emptyMap(), failing = setOf(SystemLogger.STATUS_COMMAND))
        val error = runCatching { SystemLoggerCheck(shell, wait = {}).run(measureSeconds = 10) }.exceptionOrNull()
        assertTrue(error is IllegalStateException)
        assertFalse(shell.calls.contains(SystemLogger.STOP_TEST_COMMAND))
    }

    @Test
    fun `deleting old pieces returns freed and left sizes, and the code when Shizuku fails`() = runTest {
        val shell = Shell(mapOf(SystemLogger.CLEAN_COMMAND to listOf("before=1012440\nafter=0\n")))
        assertEquals(CleanResult(0, 1012440, 0, emptyList()), SystemLoggerCheck(shell, wait = {}).deleteOldPieces())
        val dead = Shell(emptyMap(), failing = setOf(SystemLogger.CLEAN_COMMAND))
        assertEquals(-1, SystemLoggerCheck(dead, wait = {}).deleteOldPieces().code)
    }

    @Test
    fun `delete result reads plainly in every case`() {
        assertEquals("Освобождено 989 МБ", SystemLoggerCheck.cleanText(CleanResult(0, 1012440, 0, emptyList())))
        assertEquals("Освобождено 512 КБ", SystemLoggerCheck.cleanText(CleanResult(0, 512, 0, emptyList())))
        assertEquals(
            "Освобождено 1 МБ. Часть файлов удалить не удалось, осталось 2 МБ",
            SystemLoggerCheck.cleanText(CleanResult(0, 1024, 2048, listOf("rm: x: Is a directory"))),
        )
        assertEquals("Удалено", SystemLoggerCheck.cleanText(CleanResult(0, null, null, emptyList())))
        assertEquals(
            "Не успело за 60 с — часть файлов могла удалиться. Обновите вкладку",
            SystemLoggerCheck.cleanText(CleanResult(124, null, null, emptyList())),
        )
        assertEquals("Удалить не удалось — нужен полный режим", SystemLoggerCheck.cleanText(CleanResult(-1, null, null, emptyList())))
    }

    @Test
    fun `status returns null when the command fails`() = runTest {
        assertNull(SystemLoggerCheck(Shell(emptyMap(), failing = setOf(SystemLogger.STATUS_COMMAND)), wait = {}).status())
        val ok = Shell(mapOf(SystemLogger.STATUS_COMMAND to listOf(status("stopped", 1) + "oldkb=5000\n")))
        assertEquals(5000L, SystemLoggerCheck(ok, wait = {}).status()!!.oldPiecesKb)
    }

    @Test
    fun `summary lines say what was found in plain words`() {
        val st = SystemLogger.parseStatus(status("running", 1))
        val lines = SystemLoggerCheck.summary(SystemLoggerCheck.Report(
                st, 150.0, app.mcleaner.core.diag.StopTest("stopped", "running"),
                listOf(app.mcleaner.core.diag.Writer("CarService", 700, 3)), parsedLines = 1000,
            ))
        val text = lines.joinToString("\n")
        assertTrue(text, text.contains("Permissive"))
        assertTrue(text, text.contains("992 МБ"))
        assertTrue(text, text.contains("150 КБ/с"))
        assertTrue(text, text.contains("останавливается"))
        assertTrue(text, text.contains("из последних 1000 строк"))
        assertTrue(text, text.contains("CarService — 700 (70%), предупреждений и ошибок 3"))
    }
}
