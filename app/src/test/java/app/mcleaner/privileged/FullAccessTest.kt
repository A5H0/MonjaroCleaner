package app.mcleaner.privileged

import app.mcleaner.core.model.ShellResult
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FullAccessTest {
    private val root = FakePrivileged(available = false)
    private val shizuku = FakePrivileged()
    private val access = FirstAvailable(root, shizuku)

    @Test
    fun `root takes over when it is there, Shizuku fills in until then`() = runTest {
        access.exec("a")
        root.available = true
        access.exec("b")
        access.execLong("c", 1)
        access.deleteCache("com.a", 0)
        access.removeTasks(listOf("com.a"), 0)
        assertEquals(listOf("a"), shizuku.calls)
        assertEquals(listOf("b", "c"), root.calls)
        assertEquals(listOf("com.a" to 0), root.deleteCacheCalls)
        assertTrue(shizuku.removedTasks.isEmpty())
        root.available = false
        shizuku.available = false
        assertFalse(access.isAvailable)
        assertEquals(ShellResult(-1, "dead"), access.exec("d"))
    }
}
