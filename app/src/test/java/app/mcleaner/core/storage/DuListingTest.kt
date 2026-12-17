package app.mcleaner.core.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The command cd's into the folder: du prints «.» for the folder itself and «./name» for each subfolder. */
class DuListingTest {
    private val root = "/storage/emulated/0"

    private fun out(du: String, count: Int, files: String) =
        du + "\n" + DuListing.FILES_MARK + "\n" + DuListing.COUNT_MARK + count + "\n" + files

    @Test
    fun parse_foldersFilesAndTotal_largestFirst() {
        val l = DuListing.parse(
            out(
                "19540\t./MCleaner\n12060\t./Download\n4\t./DCIM\n43780\t.",
                57,
                "2048 ./big.zip\n10 ./small.txt\n",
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
        assertEquals(root, l.path)
    }

    @Test
    fun parse_namesWithSpacesAndUnicode() {
        val l = DuListing.parse(
            out("100\t./Мои фото\n50\t./ My  music \n150\t.", 1, "3 ./Мои фото.txt\n"),
            root, 0,
        )
        assertEquals(listOf("Мои фото", " My  music "), l.folders.map { it.name })
        assertEquals(listOf("Мои фото.txt"), l.files.map { it.name })
    }

    @Test
    fun parse_unsortedInput_sortedBySizeThenName() {
        val l = DuListing.parse(out("4\t./b\n900\t./x\n4\t./a\n908\t.", 0, ""), root, 0)
        assertEquals(listOf("x", "a", "b"), l.folders.map { it.name })
    }

    @Test
    fun parse_permissionDeniedAndErrorLinesCounted_notListed() {
        val l = DuListing.parse(
            out(
                "du: ./Android/data/com.secret: Permission denied\n" +
                    "du: No ./x: Permission denied\n" +
                    "10\t./Android\n" +
                    "garbage line\n" +
                    "20\t.",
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
            out("5\t./a/b\n7\t/data/media/0/a\n9\t./a\n16\t.", 2, "1 ./a/deep.txt\n2 ./top.txt\n"),
            "$root/", 0,
        )
        assertEquals(listOf("a"), l.folders.map { it.name })
        assertEquals(listOf("top.txt"), l.files.map { it.name })
        assertEquals(16L * 1024, l.totalBytes)
        assertEquals(root, l.path)
    }

    @Test
    fun parse_timeoutDuringDu_keepsFoldersCounted_noTotal() {
        // du streams through head: the subfolders finished before the kill arrive, the total line does not.
        val partial = DuListing.parse("10\t./a\n7\t./b\n", root, 124)
        assertFalse(partial.complete)
        assertNull(partial.totalBytes)
        assertEquals(listOf("a", "b"), partial.folders.map { it.name })
    }

    @Test
    fun parse_timeoutWhileListingFiles_keepsDuTotal() {
        val l = DuListing.parse("10\t./a\n10\t.\n${DuListing.FILES_MARK}\n", root, 124)
        assertFalse(l.complete)
        assertEquals(10L * 1024, l.totalBytes)
        assertEquals(listOf("a"), l.folders.map { it.name })
    }

    @Test
    fun parse_timeoutBeforeAnyOutput_emptyIncomplete() {
        val l = DuListing.parse("", root, 124)
        assertFalse(l.complete)
        assertTrue(l.folders.isEmpty() && l.files.isEmpty())
        assertNull(l.totalBytes)
    }

    @Test
    fun parse_noMarker_failed() {
        val l = DuListing.parse("sh: du: not found\n", root, 127)
        assertFalse(DuListing.ran("sh: du: not found\n"))
        assertTrue(DuListing.ran(out("1\t.", 0, "")))
        assertFalse(l.complete)
        assertTrue(l.folders.isEmpty())
    }

    @Test
    fun parse_windowsLineEndings() {
        val l = DuListing.parse(out("10\t./a\r\n10\t.\r", 1, "5 ./f.txt\r\n"), root, 0)
        assertEquals(listOf("a"), l.folders.map { it.name })
        assertEquals(listOf("f.txt"), l.files.map { it.name })
        assertEquals(1, l.fileCount)
        assertTrue(l.complete)
    }

    @Test
    fun command_cdIntoQuotedPath_relativePaths_capsOutput() {
        val cmd = DuListing.command("/storage/emulated/0/It's мой")
        val q = "'/storage/emulated/0/It'\\''s мой'"
        // cd failing must stop everything: find «.» would otherwise list whatever folder the shell is in.
        assertTrue(cmd, cmd.startsWith("cd $q || exit 1; du -k -d 1 . 2>&1 | head -n ${DuListing.FOLDERS_MAX};"))
        assertTrue(cmd, cmd.contains("find . -mindepth 1 -maxdepth 1 -type f -exec stat -c '%s %n' {} + 2>/dev/null | sort -rn | head -n ${DuListing.FILES_SHOWN}"))
        assertTrue(cmd, cmd.contains("echo '${DuListing.FILES_MARK}'"))
        // du must stream (no sort before head), so that a timeout still leaves the subfolders counted.
        assertFalse(cmd, cmd.substringBefore(DuListing.FILES_MARK).contains("sort"))
        assertEquals(DuListing.command("/storage/emulated/0/x"), DuListing.command("/storage/emulated/0/x/"))
    }
}
