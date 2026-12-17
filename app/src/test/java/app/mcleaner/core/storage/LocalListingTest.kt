package app.mcleaner.core.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LocalListingTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun write(path: String, size: Int) = File(tmp.root, path).apply { parentFile!!.mkdirs(); writeBytes(ByteArray(size)) }

    @Test
    fun list_foldersWithDeepSizes_filesLargestFirst() {
        write("Мои фото/a/b.jpg", 3000)
        write("Мои фото/c.jpg", 1000)
        write("Small/x", 10)
        write("big file.bin", 500)
        write("tiny.txt", 5)
        File(tmp.root, "Empty").mkdirs()

        val l = LocalListing.list(tmp.root, deadlineMs = Long.MAX_VALUE, now = { 0L })

        assertEquals(listOf("Мои фото", "Small", "Empty"), l.folders.map { it.name })
        assertEquals(4000L, l.folders[0].bytes)
        assertEquals(listOf("big file.bin", "tiny.txt"), l.files.map { it.name })
        assertEquals(2, l.fileCount)
        assertEquals(4000L + 10 + 500 + 5, l.totalBytes)
        assertTrue(l.complete)
        assertEquals(tmp.root.path, l.path)
    }

    @Test
    fun list_capsFilesShown() {
        repeat(DuListing.FILES_SHOWN + 5) { write("f$it", it + 1) }
        val l = LocalListing.list(tmp.root, deadlineMs = Long.MAX_VALUE, now = { 0L })
        assertEquals(DuListing.FILES_SHOWN, l.files.size)
        assertEquals(DuListing.FILES_SHOWN + 5, l.fileCount)
        assertEquals("f${DuListing.FILES_SHOWN + 4}", l.files.first().name)
    }

    @Test
    fun list_pastDeadline_incompleteWithoutTotal() {
        write("A/x", 10)
        write("B/y", 10)
        var t = 0L
        val l = LocalListing.list(tmp.root, deadlineMs = 1, now = { t += 10; t })
        assertFalse(l.complete)
        assertNull(l.totalBytes)
    }

    @Test
    fun list_unreadableFolder_emptyIncomplete() {
        val l = LocalListing.list(File(tmp.root, "missing"), deadlineMs = Long.MAX_VALUE, now = { 0L })
        assertFalse(l.complete)
        assertTrue(l.folders.isEmpty() && l.files.isEmpty())
        assertEquals(1, l.unreadable)
    }
}
