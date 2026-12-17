package app.mcleaner.core.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StoragePathTest {
    private val root = StoragePath("/storage/emulated/0")

    @Test
    fun child_andUp() {
        val p = root.child("Android").child("data")
        assertEquals("/storage/emulated/0/Android/data", p.path)
        assertFalse(p.isRoot)
        assertEquals("/storage/emulated/0/Android", p.up().path)
        assertEquals(root, p.up().up())
    }

    @Test
    fun up_neverAboveRoot() {
        assertEquals(root, root.up())
        assertEquals(root, root.up().up())
        assertTrue(root.isRoot)
        assertEquals("/storage/emulated/0", root.path)
    }

    @Test
    fun child_rejectsEscapes() {
        for (bad in listOf("", ".", "..", "a/b", "../x", "/", "a\u0000b")) {
            assertEquals("«$bad»", root, root.child(bad))
        }
        assertEquals(root, root.child("a").child("..").up())
    }

    @Test
    fun child_keepsSpacesUnicodeAndDots() {
        val p = root.child("Мои фото").child(" x ").child("...").child(".thumbnails")
        assertEquals("/storage/emulated/0/Мои фото/ x /.../.thumbnails", p.path)
    }

    @Test
    fun crumbs_andJumpToLevel() {
        val p = root.child("Android").child("data").child("com.example")
        assertEquals(listOf("Android", "data", "com.example"), p.relative)
        assertEquals("/storage/emulated/0/Android", p.upTo(1).path)
        assertEquals(root, p.upTo(0))
        assertEquals(root, p.upTo(-5))
        assertEquals(p, p.upTo(10))
    }

    @Test
    fun rootWithTrailingSlash_normalized() {
        assertEquals("/storage/emulated/0/a", StoragePath("/storage/emulated/0/").child("a").path)
        assertEquals("/storage/emulated/0", StoragePath("/storage/emulated/0/").path)
    }
}
