package app.mcleaner.domain

import app.mcleaner.privileged.FakePrivileged
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CacheCleanerTest {
    private val pkgs = (1..10).map { "com.p$it" }

    @Test
    fun allSucceed() = runTest {
        val fake = FakePrivileged()
        val r = CacheCleaner(fake).clearMany(pkgs, 10)
        assertEquals(CacheResult(cleared = 10, failed = emptyList(), perPackageUnsupported = false), r)
        assertEquals(10, fake.deleteCacheCalls.single { it.first == "com.p1" }.second)
    }

    @Test
    fun threeFailuresInARow_stopsEarly() = runTest {
        val fake = FakePrivileged(deleteCacheResult = { false })
        val r = CacheCleaner(fake).clearMany(pkgs, 0)
        assertEquals(3, fake.deleteCacheCalls.size)
        assertEquals(10, r.failed.size)
        assertTrue(r.perPackageUnsupported)
    }

    @Test
    fun sporadicFailure_continues() = runTest {
        val fake = FakePrivileged(deleteCacheResult = { it != "com.p2" })
        val r = CacheCleaner(fake).clearMany(pkgs, 0)
        assertEquals(9, r.cleared)
        assertEquals(listOf("com.p2"), r.failed)
        assertFalse(r.perPackageUnsupported)
    }

    private val entries = app.mcleaner.core.junk.ProtectedCache.ENTRIES
    private val backup = CacheCleaner.backupCommand(entries, "/s")
    private val restore = CacheCleaner.restoreCommand(entries, "/s")
    private fun sh(out: String, code: Int = 0) = app.mcleaner.core.model.ShellResult(code, out)

    @Test
    fun trimAll_savesTheLayoutBase_trims_thenPutsItBack() = runTest {
        // pm trim-caches empties Android/data/<pkg>/cache too (checked on API 28): the launcher's shortCut* go with it.
        val fake = FakePrivileged(responses = mutableMapOf(backup to sh("keep ecarx.launcher3 saved 3\n"), restore to sh("restore ecarx.launcher3 restored\n")))
        val r = CacheCleaner(fake, externalRoot = { "/s" }).trimAll()
        assertEquals(listOf(backup, "pm trim-caches 999G", restore), fake.calls)
        assertEquals(TrimResult(trimmed = true, backupFailed = false, kept = mapOf("ecarx.launcher3" to Kept.RESTORED)), r)
    }

    @Test
    fun trimAll_noCopy_noCleaning() = runTest {
        listOf(sh("keep ecarx.launcher3 failed\n"), sh(""), sh("keep ecarx.launcher3 saved 3\n", code = 1)).forEach { out ->
            val fake = FakePrivileged(responses = mutableMapOf(backup to out))
            val r = CacheCleaner(fake, externalRoot = { "/s" }).trimAll()
            assertEquals(listOf(backup), fake.calls)
            assertEquals(TrimResult(trimmed = false, backupFailed = true, kept = emptyMap()), r)
        }
    }

    @Test
    fun trimAll_putsBackEvenWhenTrimFails_andReportsAFailedReturn() = runTest {
        val fake = FakePrivileged(
            responses = mutableMapOf(
                backup to sh("keep ecarx.launcher3 saved 3\n"),
                "pm trim-caches 999G" to sh("Error", code = 1),
                restore to sh("restore ecarx.launcher3 failed\n"),
            ),
        )
        val r = CacheCleaner(fake, externalRoot = { "/s" }).trimAll()
        assertEquals(listOf(backup, "pm trim-caches 999G", restore), fake.calls)
        assertEquals(TrimResult(trimmed = false, backupFailed = false, kept = mapOf("ecarx.launcher3" to Kept.RESTORE_FAILED)), r)
    }

    @Test
    fun trimAll_untouchedOrNothingSaved() = runTest {
        val fake = FakePrivileged(responses = mutableMapOf(backup to sh("keep ecarx.launcher3 saved 0\n"), restore to sh("restore ecarx.launcher3 nothing\n")))
        assertEquals(mapOf("ecarx.launcher3" to Kept.NOTHING), CacheCleaner(fake, externalRoot = { "/s" }).trimAll().kept)
        fake.responses[restore] = sh("restore ecarx.launcher3 untouched\n")
        assertEquals(mapOf("ecarx.launcher3" to Kept.UNTOUCHED), CacheCleaner(fake, externalRoot = { "/s" }).trimAll().kept)
        fake.responses[restore] = sh("", code = 1)
        assertEquals(mapOf("ecarx.launcher3" to Kept.RESTORE_FAILED), CacheCleaner(fake, externalRoot = { "/s" }).trimAll().kept)
    }

    @Test
    fun backupAndRestoreCommands() {
        val dir = "'/data/local/tmp/mcleaner-keep/ecarx.launcher3'"
        // Copied and compared byte for byte; any failure stops the script before the cleaning.
        listOf("b=$dir", "d='/s/Android/data/ecarx.launcher3/cache'", "for f in \"\$d\"/shortCut*", "cmp -s", "exit 0").forEach { assertTrue(it, it in backup) }
        // Put back only when the cleaning took the files: never over a base the launcher still has. Each file is
        // copied beside its place and renamed over it, the base itself last (ls -r: shortCut-wal, -shm, shortCut).
        listOf(dir, "[ -e \"\$d/\$n\" ] || m=1", "ls -r", "mv -f", "cmp -s").forEach { assertTrue(it, it in restore) }
        assertFalse("am force-stop" in backup + restore)
    }

    @Test
    fun backupAndRestore_internalCache_keepsTheIconOrderFiles() {
        // The launcher reads the order of icons from /data/data/ecarx.launcher3/cache/cacheUtils/cdu_pa_*, and
        // pm trim-caches empties every app's internal cache: those files are copied aside with owner and mode.
        val int = "'/data/local/tmp/mcleaner-keep/ecarx.launcher3.internal'"
        listOf("i='/data/user/0/ecarx.launcher3/cache'", "c=$int", "-name 'cdu_*'", "cp -p", "cmp -s").forEach { assertTrue(it, it in backup) }
        // Without root the folder cannot be read, nor even tested (SELinux): with the app installed the copy fails
        // and nothing is cleared. A find that fails as root fails the copy too.
        assertTrue("if [ \"\$(id -u)\" != 0 ]; then if pm path 'ecarx.launcher3' >/dev/null 2>&1; then { echo \"keep ecarx.launcher3 failed\"; exit 0; }" in backup)
        assertTrue("> \"\$c.list\"; } || " in backup)
        // Back only when a file went; folders made again belong to the app, as the files do (cp -p).
        listOf("[ -e \"\$f\" ] || m=1", "stat -c %u", "chown \"\$u\"", "cp -p", "mv -f").forEach { assertTrue(it, it in restore) }
    }

    @Test
    fun externalCache_measuresThenEmptiesEachAppFolder() = runTest {
        // «; true»: folders that do not exist make du exit non-zero, which is expected and not worth a warning.
        val du = "du -sk '/s/Android/data/a.b/cache' '/s/Android/data/c.d/cache' 2>/dev/null; true"
        val fake = FakePrivileged(responses = mutableMapOf(du to app.mcleaner.core.model.ShellResult(0, "1024\t/s/Android/data/a.b/cache\n4\t/s/Android/data/c.d/cache\n")))
        val r = CacheCleaner(fake).clearExternal(listOf("a.b", "c.d"), root = "/s")
        assertEquals(du, fake.calls[0])
        val clear = fake.calls[1]
        assertTrue("find '/s/Android/data/a.b/cache' -mindepth 1 -delete" in clear)
        assertTrue("find '/s/Android/data/c.d/cache' -mindepth 1 -delete" in clear)
        // An empty folder still takes one 4 KB block: not counted as freed.
        assertEquals(1020L * 1024, r.bytes)
        assertEquals(1, r.apps)
    }

    private val launcher = "ecarx.launcher3"
    private fun keeping(user: Int = 0) = CacheCleaner.keepingCommand(launcher, user, "/s", listOf("shortCut*"), listOf("cdu_*"))

    @Test
    fun keepingCommand_clearsBothCachesButKeepsTheLayoutBase() {
        val cmd = keeping(user = 10)
        listOf(
            "'/data/user/10/ecarx.launcher3/cache'", "'/data/user/10/ecarx.launcher3/code_cache'",
            "'/data/user_de/10/ecarx.launcher3/cache'", "'/data/user_de/10/ecarx.launcher3/code_cache'",
            "'/s/Android/data/ecarx.launcher3/cache'", "! -name 'shortCut*'", "id -u",
        ).forEach { assertTrue(it, it in cmd) }
        // Only the files go; folders go with rmdir, which leaves any that still hold something.
        assertTrue("! -type d ! -name 'shortCut*' -delete" in cmd)
        assertFalse("rm " in cmd)
        // The internal cache keeps the order of icons (cacheUtils/cdu_pa_*): emptied around them, not wholesale.
        assertTrue("find \"\$d\" -mindepth 1 ! -type d ! -name 'cdu_*' -delete" in cmd)
        assertFalse("find \"\$d\" -mindepth 1 -delete" in cmd)
    }

    @Test
    fun keepingCommand_appWithoutInternalFiles_emptiesTheInternalCacheWhole() {
        val cmd = CacheCleaner.keepingCommand("a.b", 0, "/s", listOf("x*"))
        assertTrue("find \"\$d\" -mindepth 1 -delete" in cmd)
    }

    @Test
    fun protectedApp_clearedFileByFile_neverThroughDeleteCache() = runTest {
        // On Android 9 deleteCache also empties Android/data/<pkg>/cache: the launcher lost its icon layout on 2026-12-23.
        val fake = FakePrivileged(responses = mutableMapOf(keeping() to app.mcleaner.core.model.ShellResult(0, "internal=ok\nfreed_kb=2048\nkept=3\n")))
        val c = CacheCleaner(fake, externalRoot = { "/s" })
        assertEquals(KeepingResult(InternalCache.CLEARED, 2048L * 1024, kept = 3), c.clearKeeping(launcher, 0))
        assertTrue(c.clearOne(launcher, 0))
        assertTrue(fake.deleteCacheCalls.isEmpty())
        assertEquals(listOf(keeping(), keeping()), fake.calls)
    }

    @Test
    fun protectedApp_withoutRoot_onlyExternalCache() = runTest {
        val fake = FakePrivileged(responses = mutableMapOf(keeping() to app.mcleaner.core.model.ShellResult(0, "internal=denied\nfreed_kb=8\nkept=2\n")))
        val c = CacheCleaner(fake, externalRoot = { "/s" })
        assertEquals(KeepingResult(InternalCache.NO_ROOT, 8L * 1024, kept = 2), c.clearKeeping(launcher, 0))
        assertFalse(c.clearOne(launcher, 0))
        assertTrue(fake.deleteCacheCalls.isEmpty())
    }

    @Test
    fun protectedApp_partlyCleared_andFailures() = runTest {
        val fake = FakePrivileged(responses = mutableMapOf(keeping() to app.mcleaner.core.model.ShellResult(0, "internal=partly\nfreed_kb=-4\nkept=0\n")))
        assertEquals(KeepingResult(InternalCache.PARTLY, 0, kept = 0), CacheCleaner(fake, externalRoot = { "/s" }).clearKeeping(launcher, 0))

        fake.responses[keeping()] = app.mcleaner.core.model.ShellResult(1, "sh: syntax error")
        assertEquals(null, CacheCleaner(fake, externalRoot = { "/s" }).clearKeeping(launcher, 0))

        val off = FakePrivileged(available = false)
        assertEquals(null, CacheCleaner(off).clearKeeping(launcher, 0))
        assertTrue(off.calls.isEmpty() && off.deleteCacheCalls.isEmpty())
    }

    @Test
    fun clearMany_routesProtectedAppAroundDeleteCache() = runTest {
        val fake = FakePrivileged(responses = mutableMapOf(keeping() to app.mcleaner.core.model.ShellResult(0, "internal=ok\nfreed_kb=0\nkept=3\n")))
        val r = CacheCleaner(fake, externalRoot = { "/s" }).clearMany(listOf("com.p1", launcher), 0)
        assertEquals(listOf("com.p1" to 0), fake.deleteCacheCalls)
        assertEquals(2, r.cleared)
    }

    @Test
    fun externalCache_ofProtectedApp_keepsTheLayoutBase() = runTest {
        val fake = FakePrivileged()
        CacheCleaner(fake).clearExternal(listOf("a.b", launcher), root = "/s")
        val clear = fake.calls[1]
        assertTrue("find '/s/Android/data/a.b/cache' -mindepth 1 -delete" in clear)
        assertFalse("find '/s/Android/data/ecarx.launcher3/cache' -mindepth 1 -delete" in clear)
        assertTrue("find '/s/Android/data/ecarx.launcher3/cache' -mindepth 1 ! -type d ! -name 'shortCut*' -delete" in clear)
    }

    @Test
    fun externalCache_nothingToDo() = runTest {
        val fake = FakePrivileged()
        assertEquals(ExternalCacheResult(0, 0), CacheCleaner(fake).clearExternal(emptyList(), root = "/s"))
        assertTrue(fake.calls.isEmpty())
    }
}
