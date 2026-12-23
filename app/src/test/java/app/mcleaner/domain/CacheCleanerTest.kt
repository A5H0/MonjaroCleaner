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

    @Test
    fun trimAll_runsCommand() = runTest {
        val fake = FakePrivileged()
        assertTrue(CacheCleaner(fake).trimAll())
        assertEquals(listOf("pm trim-caches 999G"), fake.calls)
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
    private fun keeping(user: Int = 0) = CacheCleaner.keepingCommand(launcher, user, "/s", listOf("shortCut*"))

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
