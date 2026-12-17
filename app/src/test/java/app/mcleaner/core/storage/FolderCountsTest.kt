package app.mcleaner.core.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FolderCountsTest {
    private fun listing(path: String, bytes: Long = 1) = FolderListing(path, bytes, emptyList(), emptyList(), 0, 0, true)

    @Test
    fun begin_onceWhileCountingOrCached() {
        val c = FolderCounts()
        val t = c.begin("/a")
        assertNotNull(t)
        assertNull(c.begin("/a"))
        assertEquals(setOf("/a"), c.counting)
        assertTrue(c.finish("/a", t!!, listing("/a")))
        assertTrue(c.counting.isEmpty())
        assertEquals(listing("/a"), c.listings["/a"])
        assertNull(c.begin("/a"))
    }

    @Test
    fun invalidate_dropsCached_keepsRunningCount_dropsItsStaleResult() {
        val c = FolderCounts()
        val old = c.begin("/a")!!
        c.finish("/b", c.begin("/b")!!, listing("/b"))
        c.invalidate()
        assertTrue(c.listings.isEmpty())
        // The old count is still running: no second count of the same folder alongside it.
        assertNull(c.begin("/a"))
        assertEquals(setOf("/a"), c.counting)
        // Its result predates the invalidation: dropped, and the folder can be counted anew.
        assertFalse(c.finish("/a", old, listing("/a", 5)))
        assertNull(c.listings["/a"])
        assertTrue(c.counting.isEmpty())
        assertNotNull(c.begin("/a"))
        // «/b» was dropped by the invalidation: counted again on request.
        assertNotNull(c.begin("/b"))
    }

    @Test
    fun finish_failedCount_notCached_canRetry() {
        val c = FolderCounts()
        val t = c.begin("/a")!!
        assertFalse(c.finish("/a", t, null))
        assertTrue(c.counting.isEmpty())
        assertNotNull(c.begin("/a"))
    }

    @Test
    fun invalidateKeepingRunning_runningResultStillStored() {
        val c = FolderCounts()
        val t = c.begin("/root")!!
        c.finish("/a", c.begin("/a")!!, listing("/a"))
        // «Обновить» in another folder: cached listings go, the root count already running is kept.
        c.invalidate(keepRunning = true)
        assertTrue(c.listings.isEmpty())
        assertNull(c.begin("/root"))
        assertTrue(c.finish("/root", t, listing("/root")))
        assertEquals(listing("/root"), c.listings["/root"])
    }
}
