package app.mcleaner.core.junk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoJunkTest {
    private val root = "/storage/emulated/0"
    private val keep = setOf("ru.yandex.yandexnavi")

    private fun ok(rel: String, c: JunkCategory, systemLogs: Boolean = false) =
        AutoJunk.allowed(JunkItem(if (rel.startsWith("/")) rel else "$root/$rel", 1, c), root, keep, systemLogs)

    @Test
    fun `logs, temporary files, thumbnails and empty folders go`() {
        assertTrue(ok("Download/a.log", JunkCategory.LOGS))
        assertTrue(ok("Android/data/com.game/files/logs/a.txt", JunkCategory.LOGS))
        assertTrue(ok("Download/x.tmp", JunkCategory.TEMP))
        assertTrue(ok("DCIM/.thumbnails/1.jpg", JunkCategory.THUMBNAILS))
        assertTrue(ok("Download/old", JunkCategory.EMPTY_DIRS))
    }

    @Test
    fun `in an app's logs and crash folders only files named like logs go`() {
        listOf("logs/trip.csv", "logs/levels.dat", "logs/data", "crash/pack.gz").forEach {
            assertFalse(it, ok("Android/data/com.obd/files/$it", JunkCategory.LOGS))
        }
        listOf("logs/a.log.3", "crash/r.dmp", "logs/2026.TXT", "tombstones/tombstone_01").forEach {
            assertTrue(it, ok("Android/data/com.obd/files/$it", JunkCategory.LOGS))
        }
        assertTrue(ok("java_pid1.hprof", JunkCategory.LOGS))
        assertTrue(ok("bugreports/bugreport-kx11-2026-12-01.zip", JunkCategory.LOGS))
    }

    @Test
    fun `the car launcher's cache with the icon layout is never cleaned automatically`() {
        listOf(JunkCategory.TEMP, JunkCategory.LOGS, JunkCategory.EMPTY_DIRS).forEach { c ->
            assertFalse(c.name, ok("Android/data/ecarx.launcher3/cache", c))
            assertFalse(c.name, ok("Android/data/ecarx.launcher3/cache/shortCut-wal", c))
            assertFalse(c.name, ok("Android/data/ecarx.launcher3/cache/old/a.log", c))
        }
    }

    @Test
    fun `everything else waits for the user`() {
        val safe = setOf(JunkCategory.LOGS, JunkCategory.TEMP, JunkCategory.THUMBNAILS, JunkCategory.EMPTY_DIRS)
        JunkCategory.entries.filter { it !in safe }.forEach { assertFalse(it.name, ok("Download/a", it, systemLogs = true)) }
    }

    @Test
    fun `whitelisted and car apps and whole cache folders stay`() {
        assertFalse(ok("Android/data/ru.yandex.yandexnavi/files/a.log", JunkCategory.LOGS))
        assertFalse(ok("Android/data/ecarx.launcher3/files/crash/a.txt", JunkCategory.LOGS))
        assertFalse(ok("Android/data/com.cam.geely/files/log/a.log", JunkCategory.LOGS))
        assertFalse(ok("Android/data/com.game/cache", JunkCategory.TEMP))
    }

    @Test
    fun `the firmware's folders and empty folders at the storage root stay`() {
        listOf("XUI", "dimmenu", "kanzi", "vr", "data", "bluetooth", "ecarx_logs", "Geely").forEach {
            assertFalse(it, ok("$it/sub/a.log", JunkCategory.LOGS))
            assertFalse(it, ok("$it/sub", JunkCategory.EMPTY_DIRS))
        }
        assertFalse(ok("newfolder", JunkCategory.EMPTY_DIRS))
        assertTrue(ok("a.log", JunkCategory.LOGS))
    }

    @Test
    fun `system logs only when asked for, network captures never`() {
        val piece = "/data/log/log_logcat@19700101_00-00-02-785-PC_4929.log.001"
        assertFalse(ok(piece, JunkCategory.SYSTEM_LOGS))
        assertTrue(ok(piece, JunkCategory.SYSTEM_LOGS, systemLogs = true))
        assertFalse(ok("/data/tcpdump/a.pcap", JunkCategory.NET_CAPTURES, systemLogs = true))
        assertFalse(ok("/data/other/a.log", JunkCategory.LOGS, systemLogs = true))
    }
}

class AutoCleanScheduleTest {
    private val hour = 3600_000L
    private val day = 24 * hour
    private val now = 20_000 * day
    private val up = 20 * 60_000L

    private fun due(f: AutoCleanFrequency, last: Long?, uptime: Long = up, at: Long = now) = AutoCleanSchedule.due(f, last, at, uptime)

    @Test
    fun `off never runs`() {
        assertFalse(due(AutoCleanFrequency.OFF, null))
        assertFalse(due(AutoCleanFrequency.OFF, now - 100 * day))
        assertEquals(null, AutoCleanSchedule.nextRunMs(AutoCleanFrequency.OFF, now, now))
    }

    @Test
    fun `next run is a period after the last one, a little early so that daily fits a daily drive`() {
        assertEquals(now + 20 * hour, AutoCleanSchedule.nextRunMs(AutoCleanFrequency.DAILY, now, now))
        assertEquals(now + 3 * day - 4 * hour, AutoCleanSchedule.nextRunMs(AutoCleanFrequency.EVERY_3_DAYS, now, now))
        assertEquals(now + 7 * day - 4 * hour, AutoCleanSchedule.nextRunMs(AutoCleanFrequency.WEEKLY, now, now))
        assertEquals(now + 30 * day - 4 * hour, AutoCleanSchedule.nextRunMs(AutoCleanFrequency.MONTHLY, now, now))
        assertFalse(due(AutoCleanFrequency.DAILY, now - 19 * hour))
        assertTrue(due(AutoCleanFrequency.DAILY, now - 21 * hour))
    }

    @Test
    fun `first run and a clock that jumped back are due now`() {
        assertEquals(now, AutoCleanSchedule.nextRunMs(AutoCleanFrequency.WEEKLY, null, now))
        assertTrue(due(AutoCleanFrequency.WEEKLY, null))
        assertTrue(due(AutoCleanFrequency.WEEKLY, now + 300 * day))
    }

    @Test
    fun `a run missed while the car was off happens at the next start, after the busy first minutes`() {
        val last = now - 9 * day
        assertFalse(due(AutoCleanFrequency.WEEKLY, last, uptime = 3 * 60_000L))
        assertTrue(due(AutoCleanFrequency.WEEKLY, last, uptime = AutoCleanSchedule.MIN_UPTIME_MS))
        assertEquals(AutoCleanSchedule.MIN_UPTIME_MS - 30_000L, AutoCleanSchedule.startDelayMs(30_000L))
        assertEquals(0L, AutoCleanSchedule.startDelayMs(5 * hour))
    }

    @Test
    fun `a new frequency counts from the same last run`() {
        val last = now - 2 * day
        assertFalse(due(AutoCleanFrequency.MONTHLY, last))
        assertTrue(due(AutoCleanFrequency.DAILY, last))
        assertFalse(due(AutoCleanFrequency.WEEKLY, last))
    }

    @Test
    fun `nothing runs before the unit's clock is set`() {
        assertFalse(due(AutoCleanFrequency.DAILY, null, at = 5 * 60_000L))
    }

    @Test
    fun `too early is not the same as not due`() {
        assertTrue(AutoCleanSchedule.tooEarly(now, 2 * 60_000L))
        assertTrue(AutoCleanSchedule.tooEarly(5 * 60_000L, up))
        assertFalse(AutoCleanSchedule.tooEarly(now, up))
        // Started ahead of time (the clock jumped): the next try comes right when the wait is over.
        assertEquals(8 * 60_000L, AutoCleanSchedule.tryAgainDelayMs(2 * 60_000L))
        // Only the clock is missing: GPS may set it any minute.
        assertEquals(5 * 60_000L, AutoCleanSchedule.tryAgainDelayMs(up))
    }

    @Test
    fun `names from settings, unknown is off`() {
        assertEquals(AutoCleanFrequency.WEEKLY, AutoCleanFrequency.of("WEEKLY"))
        assertEquals(AutoCleanFrequency.OFF, AutoCleanFrequency.of("HOURLY"))
        assertEquals(AutoCleanFrequency.OFF, AutoCleanFrequency.of(null))
    }

    @Test
    fun `the result survives storing and reads well`() {
        val done = AutoCleanResult(now, files = 12, bytes = 340, failed = 2)
        val error = AutoCleanResult(now, error = "a|b\nc")
        listOf(done, error, AutoCleanResult(now)).forEach { assertEquals(it, AutoCleanResult.decode(it.encode())) }
        assertEquals(null, AutoCleanResult.decode("junk"))
        assertEquals(null, AutoCleanResult.decode(null))
        assertEquals("удалено файлов и папок: 12, 340 Б; не удалось удалить: 2", done.text { "$it Б" })
        assertEquals("нечего удалять", AutoCleanResult(now).text { "" })
        val partly = AutoCleanResult(now, files = 3, bytes = 70, error = "не успело")
        assertEquals("не удалось: не успело; удалено файлов и папок: 3, 70 Б", partly.text { "$it Б" })
        assertEquals("не удалось: нет доступа", AutoCleanResult(now, error = "нет доступа").text { "" })
    }
}
