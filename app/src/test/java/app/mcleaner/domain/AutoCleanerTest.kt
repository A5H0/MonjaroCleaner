package app.mcleaner.domain

import app.mcleaner.core.junk.AutoCleanFrequency
import app.mcleaner.core.junk.AutoCleanResult
import app.mcleaner.core.junk.JunkScanner
import app.mcleaner.core.junk.SystemLogJunk
import app.mcleaner.core.model.ShellResult
import app.mcleaner.privileged.FakePrivileged
import app.mcleaner.privileged.Privileged
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Real time, not runTest: its virtual clock would jump past the run's time limit while files are read. */
class AutoCleanerTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val now = System.currentTimeMillis() + 48 * 3_600_000L
    private val fake = FakePrivileged()
    private val lock = Mutex()
    private var plan = AutoCleaner.Plan(AutoCleanFrequency.DAILY, systemLogs = false, whitelist = setOf("ru.yandex.yandexnavi"), lastRunMs = null)
    private var inUse: Set<String>? = emptySet()
    private var ready = true
    private var uptime = 3_600_000L
    private var timeout = 60_000L
    private var privileged: Privileged = fake
    private var root = { tmp.root }
    private val saved = mutableListOf<AutoCleanResult>()

    private fun auto() = AutoCleaner(
        cleaner = JunkCleaner(privileged, JunkScanner(now = { now }), root = { root() }, now = { now }, autoScanner = JunkCleaner.autoScanner { now }),
        lock = lock, plan = { plan }, inUse = { inUse }, ready = { ready }, save = { saved += it }, now = { now }, uptimeMs = { uptime }, timeoutMs = timeout,
    )

    private fun write(path: String, bytes: Int = 10): File = File(tmp.root, path).apply { parentFile!!.mkdirs(); writeBytes(ByteArray(bytes)) }

    @Test
    fun `deletes only what is safe and reports it`() = runBlocking {
        val gone = listOf(write("Download/a.log", 100), write("Download/b.tmp", 50))
        val kept = listOf(
            write("Download/setup.apk"), write(".Trash/old.log"), write(".adcache/1.png"), write("LOST.DIR/1"), write("XUI/x.log"),
            write("Android/data/ru.yandex.yandexnavi/files/logs/a.txt"), write("DCIM/photo.jpg"),
            write("Download/fresh.log").apply { setLastModified(now - 3 * 3_600_000L) },
            // Written this drive, before GPS set the clock.
            write("Download/1970.log").apply { setLastModified(60_000L) },
        )
        assertEquals(AutoCleaner.Outcome.DONE, auto().runIfDue())
        gone.forEach { assertFalse(it.path, it.exists()) }
        kept.forEach { assertTrue(it.path, it.exists()) }
        assertEquals(listOf(AutoCleanResult(now, files = 2, bytes = 150)), saved)
        assertTrue("no whole cache folders, no leftovers, no system logs", fake.calls.none { "du -s" in it || "ls -1d" in it || "/data/log" in it })
    }

    @Test
    fun `folders the user excluded are left alone, a sibling with the same prefix is not`() = runBlocking {
        val kept = listOf(write("Download/keep/a.log"), write("Download/keep/deep/b.tmp"))
        val gone = listOf(write("Download/keeper/c.log"), write("Download/other/d.log"))
        plan = plan.copy(excluded = setOf("${tmp.root.path}/Download/keep"))
        assertEquals(AutoCleaner.Outcome.DONE, auto().runIfDue())
        kept.forEach { assertTrue(it.path, it.exists()) }
        gone.forEach { assertFalse(it.path, it.exists()) }
    }

    @Test
    fun `apps in use keep their files, all apps do when that is unknown`() = runBlocking {
        val a = write("Android/data/com.game/files/a.log")
        inUse = setOf("com.game")
        auto().runIfDue()
        inUse = null
        plan = plan.copy(lastRunMs = null)
        auto().runIfDue()
        assertTrue(a.exists())
        assertTrue(fake.calls.none { "com.game" in it })
    }

    @Test
    fun `not due, not ready or another scan running does nothing`() = runBlocking {
        val log = write("Download/a.log")
        plan = plan.copy(lastRunMs = now - 3_600_000L)
        assertEquals(AutoCleaner.Outcome.NOT_DUE, auto().runIfDue())
        plan = plan.copy(lastRunMs = null)
        ready = false
        assertEquals(AutoCleaner.Outcome.NOT_READY, auto().runIfDue())
        ready = true
        lock.lock()
        assertEquals(AutoCleaner.Outcome.BUSY, auto().runIfDue())
        lock.unlock()
        assertTrue(log.exists())
        assertTrue(saved.isEmpty())
    }

    @Test
    fun `unreadable storage is an error, not nothing to delete`() = runBlocking {
        root = { File(tmp.root, "missing") }
        assertEquals(AutoCleaner.Outcome.FAILED, auto().runIfDue())
        assertTrue(saved.single().error != null)
        assertFalse("the lock is free again", lock.isLocked)
    }

    @Test
    fun `system logs are listed again before they are deleted in one command`() = runBlocking {
        plan = plan.copy(systemLogs = true)
        val old = now / 1000 - 48 * 3600
        val a = "/data/log/log_logcat@1-PC_1.log.001"
        val b = "/data/tombstones/tombstone_01"
        fake.responses[SystemLogJunk.LIST_COMMAND] = ShellResult(0, "$UP${now / 1000} 7 81ff /data/log/log_logcat@1-PC_2.log\n$old 1000 81ff $a\n$old 20 81a0 $b\n$old 5 81a4 /data/tcpdump/x.pcap\n")
        val del = JunkCleaner.deleteFilesCommand(listOf(a, b))
        fake.responses[del] = ShellResult(0, "$a\n")
        assertEquals(AutoCleaner.Outcome.DONE, auto().runIfDue())
        assertEquals(AutoCleanResult(now, files = 1, bytes = 1000, failed = 1), saved.single())
        assertEquals(2, fake.calls.count { it == SystemLogJunk.LIST_COMMAND })
        assertNull(fake.calls.firstOrNull { "pcap" in it && it != SystemLogJunk.LIST_COMMAND })
    }

    @Test
    fun `too early asks to be called again, however often`() = runBlocking {
        write("Download/a.log")
        uptime = 2 * 60_000L
        assertEquals(AutoCleaner.Outcome.TOO_EARLY, auto().runIfDue())
        assertTrue(saved.isEmpty())
        plan = plan.copy(frequency = AutoCleanFrequency.OFF)
        assertEquals(AutoCleaner.Outcome.NOT_DUE, auto().runIfDue())
        assertTrue(AutoCleaner.tryAgain(AutoCleaner.Outcome.TOO_EARLY, attempt = 50))
        assertTrue(AutoCleaner.tryAgain(AutoCleaner.Outcome.BUSY, attempt = 5))
        assertTrue(AutoCleaner.tryAgain(AutoCleaner.Outcome.NOT_READY, attempt = 5))
        assertFalse(AutoCleaner.tryAgain(AutoCleaner.Outcome.NOT_READY, attempt = 6))
        listOf(AutoCleaner.Outcome.DONE, AutoCleaner.Outcome.NOT_DUE, AutoCleaner.Outcome.FAILED).forEach { assertFalse(AutoCleaner.tryAgain(it, 0)) }
    }

    /** Lists the system logs once and then hangs: by then the shared storage is already cleaned. */
    private fun hangBeforeSystemLogs(reached: () -> Unit = {}) {
        plan = plan.copy(systemLogs = true)
        val old = now / 1000 - 48 * 3600
        var lists = 0
        privileged = object : Privileged by fake {
            override suspend fun exec(command: String): ShellResult {
                if (command != SystemLogJunk.LIST_COMMAND) return fake.exec(command)
                if (lists++ > 0) { reached(); awaitCancellation() }
                return ShellResult(0, "$UP$old 20 81a0 /data/tombstones/tombstone_01\n")
            }
        }
    }

    @Test
    fun `what was deleted before the time ran out is reported`() = runBlocking {
        write("Download/a.log", 100)
        timeout = 1_500
        hangBeforeSystemLogs()
        assertEquals(AutoCleaner.Outcome.FAILED, auto().runIfDue())
        assertEquals(1 to 100L, saved.single().let { it.files to it.bytes })
        assertTrue(saved.single().error != null)
    }

    @Test
    fun `what was deleted before the work was cancelled is reported`() = runBlocking {
        write("Download/a.log", 100)
        val reached = CompletableDeferred<Unit>()
        hangBeforeSystemLogs { reached.complete(Unit) }
        val job = launch { auto().runIfDue() }
        reached.await()
        job.cancelAndJoin()
        assertEquals(1 to 100L, saved.single().let { it.files to it.bytes })
        assertTrue(saved.single().error != null)
        assertFalse(lock.isLocked)
    }

    @Test
    fun `a batch the time runs out in is still counted`() = runBlocking {
        val path = write("Android/data/com.game/files/logs/a.txt", 100).path
        timeout = 1_500
        privileged = object : Privileged by fake {
            // A binder call: it cannot be interrupted, the files go anyway.
            override suspend fun execLong(command: String, timeoutMs: Long): ShellResult = withContext(Dispatchers.IO) {
                Thread.sleep(2_500)
                ShellResult(0, path)
            }
        }
        assertEquals(AutoCleaner.Outcome.FAILED, auto().runIfDue())
        assertEquals(1 to 100L, saved.single().let { it.files to it.bytes })
    }

    @Test
    fun `files in app folders go in batches, not one shell each`() = runBlocking {
        val paths = (100..349).map { write("Android/data/com.game/files/logs/$it.txt").path }
        val batches = paths.chunked(100)
        batches.forEach { fake.responses[JunkCleaner.deleteFilesCommand(it)] = ShellResult(0, it.joinToString("\n")) }
        auto().runIfDue()
        assertEquals(250, saved.single().files)
        assertEquals(3, fake.calls.size)
    }

    private companion object {
        const val UP = "3600.00 100.00\n"
    }
}
