package app.mcleaner.domain

import app.mcleaner.core.model.ShellResult
import app.mcleaner.core.storage.DuListing
import app.mcleaner.privileged.FakePrivileged
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class StorageScannerTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun scanner(fake: FakePrivileged) = StorageScanner(fake, now = { 0L })

    @Test
    fun withShizuku_runsDuThroughShell() = runTest {
        val dir = "/storage/emulated/0/Мои фото"
        val fake = FakePrivileged()
        fake.responses[DuListing.command(dir)] = ShellResult(
            0,
            "30\t$dir\n20\t$dir/2024\n${DuListing.FILES_MARK}\n${DuListing.COUNT_MARK}1\n100 $dir/a.jpg\n",
        )
        val l = scanner(fake).list(dir)
        assertEquals(listOf(DuListing.command(dir)), fake.calls)
        assertEquals(listOf("2024"), l.folders.map { it.name })
        assertEquals(listOf("a.jpg"), l.files.map { it.name })
        assertTrue(l.complete)
        assertTrue(l.viaShell)
    }

    @Test
    fun withoutShizuku_readsFilesItself() = runTest {
        File(tmp.root, "Music").mkdirs()
        File(tmp.root, "Music/song.mp3").writeBytes(ByteArray(100))
        val fake = FakePrivileged(available = false)
        val l = scanner(fake).list(tmp.root.path)
        assertTrue(fake.calls.isEmpty())
        assertEquals(listOf("Music"), l.folders.map { it.name })
        assertEquals(100L, l.folders[0].bytes)
        assertFalse(l.viaShell)
    }

    @Test
    fun shellCouldNotRunDu_fallsBackToOwnReading() = runTest {
        File(tmp.root, "Music").mkdirs()
        val fake = FakePrivileged()
        fake.responses[DuListing.command(tmp.root.path)] = ShellResult(-1, "Shizuku died")
        val l = scanner(fake).list(tmp.root.path)
        assertEquals(1, fake.calls.size)
        assertEquals(listOf("Music"), l.folders.map { it.name })
        assertFalse(l.viaShell)
    }

    @Test
    fun shellTimedOut_keepsPartialShellResult() = runTest {
        val dir = tmp.root.path
        val fake = FakePrivileged()
        fake.responses[DuListing.command(dir)] = ShellResult(124, "10\t$dir/a\n")
        val l = scanner(fake).list(dir)
        assertFalse(l.complete)
        assertEquals(listOf("a"), l.folders.map { it.name })
        assertTrue(l.viaShell)
    }
}
