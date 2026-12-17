package app.mcleaner.core.storage

import app.mcleaner.core.junk.AppStorageRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AppSpaceTest {
    private fun row(pkg: String, app: Long?, data: Long?, cache: Long? = null, ext: Long? = null, label: String = pkg) =
        AppStorageRow(pkg, label, false, cache, ext, data, app)

    @Test
    fun sorted_byTotalAppPlusData_unknownLast_thenLabel() {
        val rows = listOf(
            row("small", 10, 5),
            row("unknown", null, null, label = "Alpha"),
            row("big", 100, 900),
            row("mid", 500, null),
            row("same2", 7, 8, label = "b"),
            row("same1", 10, 5, label = "a"),
        )
        assertEquals(listOf("big", "mid", "same1", "same2", "small", "unknown"), AppSpace.sorted(rows).map { it.packageName })
    }

    @Test
    fun total_appPlusData_nullWhenBothUnknown() {
        assertEquals(15L, AppSpace.total(row("a", 10, 5)))
        assertEquals(10L, AppSpace.total(row("a", 10, null)))
        assertNull(AppSpace.total(row("a", null, null)))
    }

    @Test
    fun sumByUid_sharedUidCountedOnce() {
        // Packages sharing a UID each report the whole UID's storage: count it once.
        val rows = listOf(row("media", 10, 9), row("mtp", 10, 9), row("user", 100, 50), row("nouid", 1, 1), row("unknown", null, null))
        val uids = mapOf("media" to 10035, "mtp" to 10035, "user" to 10073, "unknown" to 10080)
        assertEquals(19L + 150 + 2, AppSpace.sumByUid(rows, uids))
        // Without UIDs (the lookup failed) every package counts.
        assertEquals(19L + 19 + 150 + 2, AppSpace.sumByUid(rows, emptyMap()))
    }

    @Test
    fun sumByUid_orderIndependent_unknownSiblingFirst() {
        val rows = listOf(row("a", null, null), row("b", 10, 9))
        assertEquals(19L, AppSpace.sumByUid(rows, mapOf("a" to 1000, "b" to 1000)))
    }

    @Test
    fun cacheByUid_statsCacheOncePerUid_externalPerPackage() {
        // The system's cache figure is the whole UID's; each package's Android/data/<pkg>/cache is its own.
        val rows = listOf(
            row("s1", 1, 100, cache = 30, ext = 5),
            row("s2", 1, 100, cache = 30, ext = 4),
            row("user", 1, 100, cache = 7, ext = 20),
            row("nouid", 1, 100, cache = 3),
        )
        val uids = mapOf("s1" to 1000, "s2" to 1000, "user" to 10073)
        assertEquals(30L + 20 + 3, AppSpace.cacheByUid(rows, uids))
        // External caches bigger than the UID's figure: they are counted instead (the bigger of the two, as per app).
        val ext = listOf(row("s1", 1, 100, cache = 5, ext = 40), row("s2", 1, 100, cache = 5, ext = 30))
        assertEquals(70L, AppSpace.cacheByUid(ext, mapOf("s1" to 1, "s2" to 1)))
        assertEquals(40L + 30, AppSpace.cacheByUid(ext, emptyMap()))
    }

    @Test
    fun byUid_emptyAndNullGroups() {
        assertEquals(0L, AppSpace.sumByUid(emptyList(), emptyMap()))
        assertEquals(0L, AppSpace.cacheByUid(emptyList(), emptyMap()))
        val rows = listOf(row("a", null, null), row("b", 1, 9, cache = null, ext = null), row("c", 1, 9, cache = 4))
        assertEquals(10L, AppSpace.sumByUid(rows.take(2), mapOf("a" to 1, "b" to 1)))
        assertEquals(0L, AppSpace.cacheByUid(rows.take(2), mapOf("a" to 1, "b" to 1)))
        assertEquals(4L, AppSpace.cacheByUid(rows, mapOf("a" to 1, "b" to 1, "c" to 1)))
    }

    @Test
    fun sharingUid_otherPackagesOfTheSameUid() {
        val rows = listOf(row("media", 10, 9, label = "Media Storage"), row("mtp", 10, 9, label = "MTP Host"), row("user", 100, 50))
        val uids = mapOf("media" to 10035, "mtp" to 10035, "user" to 10073)
        assertEquals(listOf("MTP Host"), AppSpace.sharingUid(rows[0], rows, uids).map { it.label })
        assertEquals(emptyList<String>(), AppSpace.sharingUid(rows[2], rows, uids).map { it.label })
        assertEquals(emptyList<String>(), AppSpace.sharingUid(rows[0], rows, emptyMap()).map { it.label })
    }

    @Test
    fun cache_biggerOfStatsAndExternal() {
        assertEquals(30L, AppSpace.cache(row("a", 1, 100, cache = 30, ext = 20)))
        assertEquals(20L, AppSpace.cache(row("a", 1, 100, cache = null, ext = 20)))
        assertNull(AppSpace.cache(row("a", 1, 100)))
    }

    @Test
    fun split_dataWithoutCache_neverNegative() {
        assertEquals(AppSpace.Split(program = 10, data = 70, cache = 30), AppSpace.split(row("a", 10, 100, cache = 30)))
        // Firmware reporting cache bigger than data: the cache is clipped to the data.
        assertEquals(AppSpace.Split(program = 10, data = 0, cache = 100), AppSpace.split(row("a", 10, 100, cache = 300)))
        assertEquals(AppSpace.Split(program = 0, data = 0, cache = 0), AppSpace.split(row("a", null, null)))
        // The external cache is not part of the split: it lies on shared storage and may or may not be in «data».
        assertEquals(AppSpace.Split(program = 1, data = 9, cache = 0), AppSpace.split(row("a", 1, 9, ext = 500)))
    }

    @Test
    fun share_clampedFraction() {
        assertEquals(0.25f, AppSpace.share(25, 100), 0.0001f)
        assertEquals(1f, AppSpace.share(250, 100), 0.0001f)
        assertEquals(0f, AppSpace.share(10, 0), 0.0001f)
        assertEquals(0f, AppSpace.share(-5, 100), 0.0001f)
        assertEquals(0f, AppSpace.share(null, 100), 0.0001f)
    }

    @Test
    fun volume_usedAndFree() {
        val v = VolumeSpace(totalBytes = 100, freeBytes = 30)
        assertEquals(70L, v.usedBytes)
        assertEquals(0L, VolumeSpace(totalBytes = 10, freeBytes = 30).usedBytes)
    }
}
