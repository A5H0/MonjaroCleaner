package app.mcleaner.core.junk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppCacheFilterTest {
    private val whitelist = setOf("ru.yandex.yandexnavi")

    @Test
    fun packageFromPath() {
        assertEquals("com.x.y", AppCacheFilter.packageOf("/storage/emulated/0/Android/data/com.x.y/cache"))
        assertNull(AppCacheFilter.packageOf("/storage/emulated/0/Download/cache"))
    }

    @Test
    fun ordinaryApp_allowed() {
        assertTrue(AppCacheFilter.allowed("/sdcard/Android/data/com.example.game/cache", whitelist))
    }

    @Test
    fun whitelistedAndCarApps_excluded() {
        assertFalse(AppCacheFilter.allowed("/sdcard/Android/data/ru.yandex.yandexnavi/cache", whitelist))
        assertFalse(AppCacheFilter.allowed("/sdcard/Android/data/com.ecarx.map/cache", whitelist))
        assertFalse(AppCacheFilter.allowed("/sdcard/Android/data/com.geely.radio/cache", whitelist))
    }

    @Test
    fun carLauncherCache_holdsTheIconLayout_neverOffered() {
        assertFalse(AppCacheFilter.allowed("/storage/emulated/0/Android/data/ecarx.launcher3/cache", emptySet()))
        assertTrue(AppCacheFilter.protectedOwner("/storage/emulated/0/Android/data/ecarx.launcher3/cache/shortCut-wal", emptySet()))
        assertTrue(AppCacheFilter.neverDeleted("/storage/emulated/0/Android/data/ecarx.launcher3/cache/shortCut-wal"))
        assertTrue(AppCacheFilter.neverDeleted("/storage/emulated/0/Android/media/com.geely.radio/a.log"))
        // The dashcam's files may go by hand, and are kept out of the scan by [protectedOwner].
        assertFalse(AppCacheFilter.neverDeleted("/storage/emulated/0/Android/data/com.cam.geely/files/a.log"))
        assertFalse(AppCacheFilter.neverDeleted("/storage/emulated/0/Android/data/com.example.game/cache/a.tmp"))
        assertFalse(AppCacheFilter.neverDeleted("/storage/emulated/0/Download/ecarx.launcher3/a.log"))
    }

    @Test
    fun unparsablePath_excluded() {
        assertFalse(AppCacheFilter.allowed("/sdcard/weird", whitelist))
    }

    @Test
    fun invalidPackageName_excluded() {
        assertFalse(AppCacheFilter.allowed("/sdcard/Android/data/../cache", whitelist))
        assertFalse(AppCacheFilter.allowed("/sdcard/Android/data/x/cache", whitelist))
    }

    @Test
    fun ownerOfAppFolders() {
        assertEquals("com.x.y", AppCacheFilter.ownerOf("/sdcard/Android/data/com.x.y/files/a.log"))
        assertEquals("com.x.y", AppCacheFilter.ownerOf("/sdcard/Android/media/com.x.y"))
        assertEquals("com.x.y", AppCacheFilter.ownerOf("/sdcard/Android/data/com.x.y/cache"))
        assertNull(AppCacheFilter.ownerOf("/sdcard/Download/a.log"))
        assertNull(AppCacheFilter.ownerOf("/sdcard/Android/obb/com.x.y/main.obb"))
    }

    @Test
    fun protectedOwner_whitelistAndCar() {
        assertTrue(AppCacheFilter.protectedOwner("/sdcard/Android/data/ru.yandex.yandexnavi/files/a.log", whitelist))
        assertTrue(AppCacheFilter.protectedOwner("/sdcard/Android/media/com.geely.music/b.log", whitelist))
        assertFalse(AppCacheFilter.protectedOwner("/sdcard/Android/data/com.example.game/files/a.log", whitelist))
        assertFalse(AppCacheFilter.protectedOwner("/sdcard/Download/a.log", whitelist))
    }

    @Test
    fun `cache inside a folder-test copy is never an app cache`() {
        org.junit.Assert.assertFalse(AppCacheFilter.allowed("/sdcard/Android/data/com.x.mcleaner-bak-20261208-214000/cache", emptySet()))
        org.junit.Assert.assertFalse(AppCacheFilter.allowed("/sdcard/Android/data/com.x.mcleaner-new-20261208-214000/cache", emptySet()))
    }

    @Test
    fun `folders of the Monjaro's own apps are never junk`() {
        listOf("ecarx.launcher3", "ecarx.settings", "ecarx.notificationcenterui", "net.easyconn", "com.cam.geely").forEach { pkg ->
            assertFalse(pkg, AppCacheFilter.allowed("/storage/emulated/0/Android/data/$pkg/cache", emptySet()))
            assertTrue(pkg, AppCacheFilter.protectedOwner("/storage/emulated/0/Android/data/$pkg/files/crash/a.log", emptySet()))
        }
    }
}
