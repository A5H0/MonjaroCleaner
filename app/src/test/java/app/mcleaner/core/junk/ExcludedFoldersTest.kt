package app.mcleaner.core.junk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExcludedFoldersTest {
    @Test
    fun `normalize keeps an absolute folder path and drops the trailing slash`() {
        assertEquals("/storage/emulated/0/Download", ExcludedFolders.normalize("/storage/emulated/0/Download/"))
        assertEquals("/a b/c", ExcludedFolders.normalize("  /a b/c  "))
    }

    @Test
    fun `normalize refuses what is not a usable folder path`() {
        listOf("", "/", "//", "Download", "../x", "/a/../b", "/a/./b", "/a//b", "/a\nb", "/a\u0000b", "/" + "x".repeat(1100))
            .forEach { assertNull("«$it»", ExcludedFolders.normalize(it)) }
    }

    @Test
    fun `a folder covers itself and what is inside, not a sibling with the same prefix`() {
        assertTrue(ExcludedFolders.covers("/a/b", "/a/b"))
        assertTrue(ExcludedFolders.covers("/a/b", "/a/b/c/d.log"))
        assertFalse(ExcludedFolders.covers("/a/b", "/a/bc"))
        assertFalse(ExcludedFolders.covers("/a/b", "/a"))
    }

    @Test
    fun `matching ignores case`() {
        assertTrue(ExcludedFolders.covers("/sdcard/Download", "/sdcard/download/x.log"))
    }

    @Test
    fun `blocks also stops a folder that holds an excluded one`() {
        val ex = setOf("/s/Android/data/com.x/keep")
        assertTrue(ExcludedFolders.blocks(ex, "/s/Android/data/com.x/keep/a.log"))
        assertTrue(ExcludedFolders.blocks(ex, "/s/Android/data/com.x"))
        assertFalse(ExcludedFolders.blocks(ex, "/s/Android/data/com.x/files"))
        assertFalse(ExcludedFolders.blocks(emptySet(), "/s/Android/data/com.x"))
    }
}
