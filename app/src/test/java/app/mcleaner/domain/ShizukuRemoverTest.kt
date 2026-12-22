package app.mcleaner.domain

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
    private var others: List<String>? = emptyList()
    private var boots = setOf(1, 2)
    private val remover = ShizukuRemover(root, { boots }, { true }, { others })

    @Test
    fun `removes when nobody needs it`() = runTest {
        assertEquals(ShizukuRemoval.Verdict.Allowed, remover.verdict())
        assertTrue(remover.remove())
        assertEquals(listOf(command), root.calls)
    }

    @Test
    fun `checks again before removing`() = runTest {
        others = listOf("SD Maid")
        assertFalse(remover.remove())
        others = null
        assertFalse(remover.remove())
        others = emptyList()
        boots = setOf(2)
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
}
