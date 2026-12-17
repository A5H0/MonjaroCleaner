package app.mcleaner.core.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DuListingTest {
    private val root = "/storage/emulated/0"

    private fun out(du: String, count: Int, files: String) =
        du + "\n" + DuListing.FILES_MARK + "\n" + DuListing.COUNT_MARK + count + "\n" + files

    @Test
    fun parse_foldersFilesAndTotal_largestFirst() {
        val l = DuListing.parse(
            out(
                "43780\t$root\n19540\t$root/MCleaner\n12060\t$root/Download\n4\t$root/DCIM",
                57,
                "2048 $root/big.zip\n10 $root/small.txt\n",
            ),
            root, 0,
        )
        assertEquals(43780L * 1024, l.totalBytes)
        assertEquals(listOf("MCleaner", "Download", "DCIM"), l.folders.map { it.name })
        assertEquals(19540L * 1024, l.folders[0].bytes)
        assertTrue(l.folders.all { it.isDir })
        assertEquals(listOf(StorageEntry("big.zip", 2048, false), StorageEntry("small.txt", 10, false)), l.files)
        assertEquals(57, l.fileCount)
        assertEquals(0, l.unreadable)
        assertTrue(l.complete)
    }

    @Test
    fun parse_namesWithSpacesAndUnicode() {
        val l = DuListing.parse(
            out(
                "100\t$root/Мои фото\n50\t$root/ My  music \n150\t$root",
                1,
                "3 $root/Мои фото.txt\n",
            ),
            root, 0,
        )
        assertEquals(listOf("Мои фото", " My  music "), l.folders.map { it.name })
        assertEquals(listOf("Мои фото.txt"), l.files.map { it.name })
    }

    @Test
    fun parse_unsortedInput_sortedBySizeThenName() {
        val l = DuListing.parse(out("4\t$root/b\n900\t$root/x\n4\t$root/a\n908\t$root", 0, ""), root, 0)
        assertEquals(listOf("x", "a", "b"), l.folders.map { it.name })
    }

    @Test
    fun parse_permissionDeniedAndErrorLinesCounted_notListed() {
        val l = DuListing.parse(
            out(
                "du: $root/Android/data/com.secret: Permission denied\n" +
                    "du: No $root/x: Permission denied\n" +
                    "10\t$root/Android\n" +
                    "garbage line\n" +
                    "20\t$root",
                0, "",
            ),
            root, 1,
        )
        assertEquals(listOf("Android"), l.folders.map { it.name })
        assertEquals(2, l.unreadable)
        assertEquals(20L * 1024, l.totalBytes)
        assertTrue(l.complete)
    }

    @Test
    fun parse_ignoresDeeperAndForeignPaths_andTrailingSlashOfDir() {
        val l = DuListing.parse(
            out("5\t$root/a/b\n7\t/data/media/0/a\n9\t$root/a\n16\t$root/", 2, "1 $root/a/deep.txt\n2 $root/top.txt\n"),
            "$root/", 0,
        )
        assertEquals(listOf("a"), l.folders.map { it.name })
        assertEquals(listOf("top.txt"), l.files.map { it.name })
        assertEquals(16L * 1024, l.totalBytes)
        assertEquals(root, l.path)
    }

    @Test
    fun parse_timeoutOrTooMuchOutput_incomplete() {
        val partial = DuListing.parse("10\t$root/a\n", root, 124)
        assertFalse(partial.complete)
        assertNull(partial.totalBytes)
        assertEquals(listOf("a"), partial.folders.map { it.name })
        assertFalse(DuListing.parse(out("10\t$root/a\n10\t$root", 0, ""), root, 125).complete)
    }

    @Test
    fun parse_noMarker_failed() {
        val l = DuListing.parse("sh: du: not found\n", root, 127)
        assertFalse(DuListing.ran("sh: du: not found\n"))
        assertTrue(DuListing.ran(out("1\t$root", 0, "")))
        assertFalse(l.complete)
        assertTrue(l.folders.isEmpty())
    }

    @Test
    fun parse_windowsLineEndings() {
        val l = DuListing.parse(out("10\t$root/a\r\n10\t$root\r", 1, "5 $root/f.txt\r\n"), root, 0)
        assertEquals(listOf("a"), l.folders.map { it.name })
        assertEquals(listOf("f.txt"), l.files.map { it.name })
        assertEquals(1, l.fileCount)
    }

    @Test
    fun command_quotesPathOnce_capsOutput() {
        val cmd = DuListing.command("/storage/emulated/0/It's мой")
        val q = "'/storage/emulated/0/It'\\''s мой'"
        assertTrue(cmd, cmd.startsWith("du -k -d 1 $q 2>&1 | sort -rn | head -n ${DuListing.FOLDERS_MAX};"))
        assertTrue(cmd, cmd.contains("find $q -mindepth 1 -maxdepth 1 -type f -exec stat -c '%s %n' {} + 2>/dev/null | sort -rn | head -n ${DuListing.FILES_SHOWN}"))
        assertTrue(cmd, cmd.contains("echo '${DuListing.FILES_MARK}'"))
        // A trailing slash would make du print paths with a double slash.
        assertEquals(DuListing.command("/storage/emulated/0/x"), DuListing.command("/storage/emulated/0/x/"))
    }
}
