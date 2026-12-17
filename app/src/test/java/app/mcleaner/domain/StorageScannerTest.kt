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
            "20\t./2024\n30\t.\n${DuListing.FILES_MARK}\n${DuListing.COUNT_MARK}1\n100 ./a.jpg\n",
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
        fake.responses[DuListing.command(dir)] = ShellResult(124, "10\t./a\n")
        val l = scanner(fake).list(dir)
        assertFalse(l.complete)
        assertEquals(listOf("a"), l.folders.map { it.name })
        assertTrue(l.viaShell)
    }

    @Test
    fun shellTimedOutWithNothingCounted_incompleteNotReadAgain() = runTest {
        File(tmp.root, "Music").mkdirs()
        val fake = FakePrivileged()
        fake.responses[DuListing.command(tmp.root.path)] = ShellResult(124, "")
        val l = scanner(fake).list(tmp.root.path)
        // Reading it again ourselves would take as long: report the count as unfinished.
        assertFalse(l.complete)
        assertTrue(l.folders.isEmpty())
        assertTrue(l.viaShell)
    }

    @Test
    fun shellOutputTooLarge_fallsBackToOwnReading() = runTest {
        File(tmp.root, "Music").mkdirs()
        val fake = FakePrivileged()
        fake.responses[DuListing.command(tmp.root.path)] = ShellResult(125, "output exceeds 200000 chars")
        val l = scanner(fake).list(tmp.root.path)
        assertEquals(listOf("Music"), l.folders.map { it.name })
        assertFalse(l.viaShell)
    }

    @Test
    fun cdRefused_fallsBackToOwnReading() = runTest {
        val dir = File(tmp.root, "gone").path
        val fake = FakePrivileged()
        fake.responses[DuListing.command(dir)] = ShellResult(1, "/system/bin/sh: cd: $dir: No such file or directory\n")
        val l = scanner(fake).list(dir)
        assertFalse(l.complete)
        assertEquals(1, l.unreadable)
        assertFalse(l.viaShell)
    }
}
