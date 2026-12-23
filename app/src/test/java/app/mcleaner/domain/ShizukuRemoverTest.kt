package app.mcleaner.domain

import app.mcleaner.core.access.ShizukuApps
import app.mcleaner.core.access.ShizukuRemoval
import app.mcleaner.core.model.ShellResult
import app.mcleaner.privileged.FakePrivileged
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShizukuRemoverTest {
    private val command = "pm uninstall moe.shizuku.privileged.api"
    private val root = FakePrivileged(responses = mutableMapOf(command to ShellResult(0, "Success\n")))
    private var others: ShizukuApps? = ShizukuApps()
    private var boots = 2
    private var there = true
    private val remover = ShizukuRemover(root, { boots }, { there }, { others })

    @Test
    fun `removes when nobody needs it`() = runTest {
        assertEquals(ShizukuRemoval.Verdict.Allowed(), remover.verdict())
        assertTrue(remover.remove())
        assertEquals(listOf(command), root.calls)
    }

    @Test
    fun `checks again before removing`() = runTest {
        others = ShizukuApps(using = listOf("SD Maid"))
        assertFalse(remover.remove())
        others = null
        assertFalse(remover.remove())
        others = ShizukuApps()
        boots = 1
        assertFalse(remover.remove())
        root.available = false
        assertFalse(remover.remove())
        assertEquals(emptyList<String>(), root.calls)
    }

    @Test
    fun `a failure is not taken for success`() = runTest {
        root.responses[command] = ShellResult(0, "Failure [DELETE_FAILED_INTERNAL_ERROR]")
        assertFalse(remover.remove())
    }

    private var agreed: Boolean? = true
    private var gone = 0
    private var told = 0
    private val farewell = ShizukuFarewell(remover, { agreed }, { gone++; there = false }, { agreed = null }, { told++ })

    @Test
    fun `goes by itself only with the user's consent`() = runTest {
        agreed = null
        farewell.ifAgreed()
        agreed = false
        farewell.ifAgreed()
        assertEquals(emptyList<String>(), root.calls)
        agreed = true
        farewell.ifAgreed()
        assertEquals(listOf(command), root.calls)
        assertEquals(1 to 1, gone to told)
    }

    /** Installed again later, Shizuku is there for a reason: the old answer must not remove it. */
    @Test
    fun `the consent is used up`() = runTest {
        assertTrue(farewell.ifAgreed())
        there = true
        assertFalse(farewell.ifAgreed())
        assertEquals(listOf(command), root.calls)
    }

    @Test
    fun `the consent ends when Shizuku was removed some other way`() = runTest {
        there = false
        farewell.ifAgreed()
        there = true
        farewell.ifAgreed()
        assertEquals(emptyList<String>(), root.calls)
        agreed = false
        farewell.forgetIfGone()
        assertEquals("still there", false, agreed)
        there = false
        farewell.forgetIfGone()
        assertEquals("asked again if it returns", null, agreed)
    }

    @Test
    fun `consent does not override the checks`() = runTest {
        boots = 1
        farewell.ifAgreed()
        boots = 2
        others = ShizukuApps(using = listOf("SD Maid"))
        farewell.ifAgreed()
        assertEquals(emptyList<String>(), root.calls)
        assertEquals(true, agreed)
        assertEquals(0 to 0, gone to told)
    }

    @Test
    fun `an app without access does not keep it`() = runTest {
        others = ShizukuApps(supporting = listOf("ZArchiver"))
        assertTrue(farewell.ifAgreed())
        assertEquals(listOf(command), root.calls)
    }

    @Test
    fun `by hand in spite of an app that uses it`() = runTest {
        others = ShizukuApps(using = listOf("SD Maid"))
        assertFalse(farewell.byHand())
        assertFalse("told about another one", farewell.byHand(listOf("ZArchiver")))
        assertEquals(emptyList<String>(), root.calls)
        assertTrue(farewell.byHand(listOf("SD Maid")))
        assertEquals(listOf(command), root.calls)
    }

    @Test
    fun `by hand needs no consent and no notification`() = runTest {
        agreed = false
        assertTrue(farewell.byHand())
        assertEquals(1 to 0, gone to told)
        there = true
        root.responses[command] = ShellResult(0, "Failure")
        assertFalse(farewell.byHand())
        assertEquals(1, gone)
    }
}
