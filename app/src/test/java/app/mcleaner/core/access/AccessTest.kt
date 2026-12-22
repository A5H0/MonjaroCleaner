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
        fun verdict(installed: Boolean = true, root: Boolean = true, boots: Set<Int> = setOf(4968, 4969), others: List<String>? = emptyList()) =
            ShizukuRemoval.verdict(installed, root, boots, others)
        assertEquals(ShizukuRemoval.Verdict.Allowed, verdict())
        assertEquals(ShizukuRemoval.Verdict.NotInstalled, verdict(installed = false))
        assertEquals(ShizukuRemoval.Verdict.NoRoot, verdict(root = false))
        assertEquals(ShizukuRemoval.Verdict.WaitForRestart, verdict(boots = setOf(4968)))
        assertEquals(ShizukuRemoval.Verdict.WaitForRestart, verdict(boots = emptySet()))
        assertEquals(ShizukuRemoval.Verdict.UsedBy(listOf("SD Maid")), verdict(others = listOf("SD Maid")))
        assertEquals("unknown is not nobody", ShizukuRemoval.Verdict.Unknown, verdict(others = null))
    }

    @Test
    fun `Shizuku is still started for others when MCleaner has root`() {
        assertTrue(ShizukuRemoval.startStillNeeded(rootReady = false, otherApps = null))
        assertTrue(ShizukuRemoval.startStillNeeded(rootReady = true, otherApps = listOf("SD Maid")))
        assertTrue(ShizukuRemoval.startStillNeeded(rootReady = true, otherApps = null))
        assertFalse(ShizukuRemoval.startStillNeeded(rootReady = true, otherApps = emptyList()))
    }

    @Test
    fun `who uses Shizuku`() {
        assertTrue(ShizukuRemoval.uses(listOf("android.permission.INTERNET", "moe.shizuku.manager.permission.API_V23"), emptyList()))
        assertTrue(ShizukuRemoval.uses(emptyList(), listOf("rikka.shizuku.ShizukuProvider")))
        assertFalse(ShizukuRemoval.uses(listOf("android.permission.INTERNET"), listOf("androidx.core.content.FileProvider")))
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
