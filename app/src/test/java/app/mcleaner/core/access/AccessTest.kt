package app.mcleaner.core.access

import app.mcleaner.privileged.ShizukuState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AccessTest {
    @Test
    fun `either way gives the full mode, root goes first`() {
        assertTrue(AccessState(RootState.READY, ShizukuState.NOT_INSTALLED).ready)
        assertTrue(AccessState(RootState.READY, ShizukuState.READY).viaRoot)
        val shizuku = AccessState(RootState.CONNECTING, ShizukuState.READY)
        assertTrue(shizuku.ready)
        assertFalse(shizuku.viaRoot)
        assertFalse(AccessState(RootState.DENIED, ShizukuState.NOT_RUNNING).ready)
    }

    @Test
    fun `Shizuku is offered only where root does not help`() {
        // No root on the unit, or root refused: Shizuku is the way.
        assertTrue(AccessState(RootState.NO_SU, ShizukuState.NOT_INSTALLED).offerShizuku)
        assertTrue(AccessState(RootState.DENIED, ShizukuState.NOT_INSTALLED).offerShizuku)
        assertTrue(AccessState(RootState.FAILED, ShizukuState.NOT_INSTALLED).offerShizuku)
        // Root is there but not turned on yet: root first. An installed Shizuku stays manageable.
        assertFalse(AccessState(RootState.OFF, ShizukuState.NOT_INSTALLED).offerShizuku)
        assertTrue(AccessState(RootState.OFF, ShizukuState.NOT_RUNNING).offerShizuku)
        assertFalse(AccessState(RootState.READY, ShizukuState.NOT_RUNNING).offerShizuku)
        assertFalse(AccessState(RootState.CONNECTING, ShizukuState.NOT_INSTALLED).offerShizuku)
    }

    private val good = "0\n/storage/emulated/0/Android/data\npackage:/data/app/app.mcleaner-1/base.apk\nservices-ok\n"

    @Test
    fun `root counts only when it can do what MCleaner needs`() {
        assertEquals(emptyList<String>(), RootCheck.problems(good))
        assertEquals(listOf("uid 2000"), RootCheck.problems(good.replaceFirst("0", "2000")))
        assertEquals(listOf("память"), RootCheck.problems(good.replace("/storage/emulated/0/Android/data\n", "")))
        assertEquals(listOf("список приложений"), RootCheck.problems(good.replace("package:", "error:")))
        assertEquals(listOf("системные службы"), RootCheck.problems(good.replace("services-ok", "")))
        assertEquals(listOf("uid ?", "память", "список приложений", "системные службы"), RootCheck.problems(""))
    }

    @Test
    fun `Shizuku goes only after root survived a restart and nobody else needs it`() {
        fun verdict(installed: Boolean = true, root: Boolean = true, boots: Int = 2, others: ShizukuApps? = ShizukuApps()) =
            ShizukuRemoval.verdict(installed, root, boots, others)
        assertEquals(ShizukuRemoval.Verdict.Allowed(), verdict())
        assertEquals(ShizukuRemoval.Verdict.NotInstalled, verdict(installed = false))
        assertEquals(ShizukuRemoval.Verdict.NoRoot, verdict(root = false))
        assertEquals(ShizukuRemoval.Verdict.WaitForRestart(), verdict(boots = 1))
        assertEquals(ShizukuRemoval.Verdict.WaitForRestart(), verdict(boots = 0))
        assertEquals("unknown is not nobody", ShizukuRemoval.Verdict.Unknown, verdict(others = null))
        val used = ShizukuApps(using = listOf("SD Maid"), supporting = listOf("ZArchiver"))
        assertEquals(ShizukuRemoval.Verdict.UsedBy(listOf("SD Maid"), rootLasts = true), verdict(others = used))
        assertEquals("not even by hand yet", ShizukuRemoval.Verdict.UsedBy(listOf("SD Maid"), rootLasts = false), verdict(boots = 1, others = used))
    }

    /** ZArchiver on the car: made for Shizuku too, never given access to it. */
    @Test
    fun `an app that only could use Shizuku does not hold it`() {
        val able = ShizukuApps(supporting = listOf("ZArchiver"))
        assertEquals(ShizukuRemoval.Verdict.Allowed(listOf("ZArchiver")), ShizukuRemoval.verdict(true, true, 2, able))
        assertEquals(ShizukuRemoval.Verdict.WaitForRestart(listOf("ZArchiver")), ShizukuRemoval.verdict(true, true, 1, able))
    }

    @Test
    fun `asks once whether Shizuku may go, and only when it could`() {
        val wait = ShizukuRemoval.Verdict.WaitForRestart(listOf("ZArchiver"))
        assertTrue(ShizukuRemoval.ask(wait, null))
        assertTrue(ShizukuRemoval.ask(ShizukuRemoval.Verdict.Allowed(), null))
        assertFalse("already answered", ShizukuRemoval.ask(wait, true))
        assertFalse("already answered", ShizukuRemoval.ask(wait, false))
        for (v in listOf(null, ShizukuRemoval.Verdict.NotInstalled, ShizukuRemoval.Verdict.NoRoot, ShizukuRemoval.Verdict.Unknown, ShizukuRemoval.Verdict.UsedBy(listOf("SD Maid"), true))) {
            assertFalse("$v", ShizukuRemoval.ask(v, null))
        }
    }

    @Test
    fun `says who holds Shizuku until the user chose to keep it`() {
        val used = ShizukuRemoval.Verdict.UsedBy(listOf("SD Maid"), true)
        assertTrue(ShizukuRemoval.explain(used, null))
        assertTrue("agreed, but it cannot go", ShizukuRemoval.explain(used, true))
        assertFalse(ShizukuRemoval.explain(used, false))
        assertFalse("nothing to do about it yet", ShizukuRemoval.explain(used.copy(rootLasts = false), null))
        assertFalse(ShizukuRemoval.explain(ShizukuRemoval.Verdict.Allowed(), null))
        assertFalse(ShizukuRemoval.explain(null, null))
    }

    @Test
    fun `by hand it goes in spite of the apps the user was told about`() {
        val used = ShizukuRemoval.Verdict.UsedBy(listOf("SD Maid"), true)
        assertTrue(ShizukuRemoval.mayRemove(ShizukuRemoval.Verdict.Allowed()))
        assertFalse(ShizukuRemoval.mayRemove(used))
        assertTrue(ShizukuRemoval.mayRemove(used, listOf("SD Maid", "ZArchiver")))
        assertFalse("another app was given access since", ShizukuRemoval.mayRemove(ShizukuRemoval.Verdict.UsedBy(listOf("SD Maid", "Swift"), true), listOf("SD Maid")))
        assertFalse("root has not lasted yet", ShizukuRemoval.mayRemove(ShizukuRemoval.Verdict.UsedBy(listOf("SD Maid"), false), listOf("SD Maid")))
        for (v in listOf(ShizukuRemoval.Verdict.WaitForRestart(), ShizukuRemoval.Verdict.Unknown, ShizukuRemoval.Verdict.NoRoot, ShizukuRemoval.Verdict.NotInstalled)) {
            assertFalse("$v", ShizukuRemoval.mayRemove(v, listOf("SD Maid")))
        }
    }

    @Test
    fun `lost root is reported when nothing else gives the full mode`() {
        fun next(shizuku: ShizukuState, root: RootState = RootState.DENIED, autostart: Boolean = false) = RootLoss.next(AccessState(root, shizuku), autostart)
        assertEquals(RootLoss.Next.OFFER_INSTALL, next(ShizukuState.NOT_INSTALLED))
        assertEquals("nothing to start", RootLoss.Next.OFFER_INSTALL, next(ShizukuState.NOT_INSTALLED, autostart = true))
        assertEquals(RootLoss.Next.OFFER_START, next(ShizukuState.NOT_RUNNING, RootState.FAILED))
        assertEquals("tells by itself if it fails", RootLoss.Next.START, next(ShizukuState.NOT_RUNNING, autostart = true))
        assertEquals("it runs already", RootLoss.Next.OFFER_GRANT, next(ShizukuState.NO_PERMISSION, autostart = true))
        assertEquals("the root manager itself is gone", RootLoss.Next.OFFER_INSTALL, next(ShizukuState.NOT_INSTALLED, RootState.NO_SU))
        assertEquals("Shizuku fills in", RootLoss.Next.NOTHING, next(ShizukuState.READY))
        assertEquals("back already", RootLoss.Next.NOTHING, next(ShizukuState.NOT_INSTALLED, RootState.READY))
        assertEquals("turned off by the user", RootLoss.Next.NOTHING, next(ShizukuState.NOT_INSTALLED, RootState.OFF))
        assertEquals("trying again", RootLoss.Next.NOTHING, next(ShizukuState.NOT_INSTALLED, RootState.CONNECTING))
    }

    @Test
    fun `Shizuku is still started for others when MCleaner has root`() {
        val able = ShizukuApps(supporting = listOf("ZArchiver"))
        assertTrue(ShizukuRemoval.startStillNeeded(rootReady = false, otherApps = null))
        assertTrue(ShizukuRemoval.startStillNeeded(rootReady = true, otherApps = ShizukuApps(using = listOf("SD Maid"))))
        assertTrue("it may be given access later", ShizukuRemoval.startStillNeeded(rootReady = true, otherApps = able))
        assertTrue(ShizukuRemoval.startStillNeeded(rootReady = true, otherApps = null))
        assertFalse(ShizukuRemoval.startStillNeeded(rootReady = true, otherApps = ShizukuApps()))
    }

    /** Grants of other Android users cannot be seen, and Shizuku would go for them too. */
    @Test
    fun `the only user of the unit`() {
        assertTrue(ShizukuRemoval.onlyUser("Users:\n\tUserInfo{0:Owner:13} running\n"))
        assertFalse(ShizukuRemoval.onlyUser("Users:\n\tUserInfo{0:Owner:13} running\n\tUserInfo{10:Guest:14}\n"))
        assertFalse("not known", ShizukuRemoval.onlyUser(""))
    }

    @Test
    fun `apps with the same name are told apart`() {
        val apps = listOf("a.one" to "Files", "b.two" to "Files", "c.three" to "ZArchiver")
        assertEquals(listOf("Files (a.one)", "Files (b.two)", "ZArchiver"), ShizukuRemoval.names(apps))
    }

    @Test
    fun `who uses Shizuku and who only could`() {
        val api = "moe.shizuku.manager.permission.API_V23"
        val net = "android.permission.INTERNET"
        val provider = listOf("rikka.shizuku.ShizukuProvider")
        fun use(permissions: Map<String, Boolean>, providers: List<String> = emptyList(), here: Boolean = true) = ShizukuRemoval.use(permissions, providers, here)
        assertEquals(ShizukuRemoval.Use.USES, use(mapOf(net to true, api to true), provider))
        assertEquals("access never given", ShizukuRemoval.Use.SUPPORTS, use(mapOf(net to true, api to false), provider))
        assertEquals(ShizukuRemoval.Use.SUPPORTS, use(mapOf(api to false)))
        assertEquals("access cannot be told", ShizukuRemoval.Use.USES, use(emptyMap(), provider))
        assertEquals("another user's app: access cannot be told", ShizukuRemoval.Use.USES, use(mapOf(api to false), here = false))
        assertEquals(ShizukuRemoval.Use.NONE, use(mapOf(net to true), listOf("androidx.core.content.FileProvider")))
        assertEquals(ShizukuRemoval.Use.NONE, use(mapOf(net to true), here = false))
    }

    @Test
    fun `pauses between background tries grow and end`() {
        assertEquals(listOf(3_000L, 10_000L, 30_000L, 60_000L, null), (1..5).map { RootRetry.pauseMs(it) })
    }

    @Test
    fun `after giving up it waits before a new series`() {
        assertTrue(RootRetry.mayStart(null, 5))
        assertFalse(RootRetry.mayStart(1_000, 60_000))
        assertTrue(RootRetry.mayStart(1_000, 601_000))
    }
}
