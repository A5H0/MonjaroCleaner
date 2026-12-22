package app.mcleaner.core.junk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LeftoversTest {
    private val root = "/storage/emulated/0"
    private val installed = (0 until Leftovers.MIN_INSTALLED).map { "com.inst.p$it" }.toSet() + "com.example.game"
    private val known = KnownPackages(installed, keptData = setOf("com.android.chrome"))

    private fun ls(vararg paths: String) = paths.joinToString("\n") { "$root/$it" }
    private val left = JunkCategory.LEFTOVERS
    private val kept = JunkCategory.KEPT_DATA

    @Test
    fun `folders of removed apps are found in data media and obb`() {
        val out = ls("Android/data/com.removed.app", "Android/media/com.removed.app", "Android/obb/com.old.game", "Android/data/com.example.game")
        assertEquals(
            listOf("$root/Android/data/com.removed.app" to left, "$root/Android/media/com.removed.app" to left, "$root/Android/obb/com.old.game" to left),
            Leftovers.candidates(out, root, known, keep = emptySet()),
        )
    }

    @Test
    fun `apps removed with kept data form their own group`() {
        val out = ls("Android/data/com.android.chrome", "Android/data/com.removed.app")
        assertEquals(
            listOf("$root/Android/data/com.android.chrome" to kept, "$root/Android/data/com.removed.app" to left),
            Leftovers.candidates(out, root, known, keep = emptySet()),
        )
    }

    @Test
    fun `kept car and odd folders are never offered`() {
        val out = ls(
            "Android/data/ru.yandex.yandexnavi", "Android/data/com.ecarx.map", "Android/data/com.geely.radio",
            "Android/data/app.mcleaner", "Android/data/notapackage", "Android/data/com.removed.app/cache",
        )
        val k = KnownPackages(installed, keptData = setOf("com.ecarx.map", "ru.yandex.yandexnavi"))
        assertTrue(Leftovers.candidates(out, root, k, keep = setOf("ru.yandex.yandexnavi", "app.mcleaner")).isEmpty())
    }

    @Test
    fun `folder names are compared without case, as the storage does`() {
        val out = ls("Android/data/Com.Example.Game", "Android/data/Com.Ecarx.Map", "Android/data/RU.YANDEX.YANDEXNAVI")
        assertTrue(Leftovers.candidates(out, root, known, keep = setOf("ru.yandex.yandexnavi")).isEmpty())
        assertFalse(Leftovers.deletable("$root/Android/data/Com.Example.Game", left, root, known, keep = emptySet()))
    }

    @Test
    fun `nothing is offered when the installed list looks broken`() {
        val out = ls("Android/data/com.removed.app", "Android/data/com.android.chrome")
        val broken = KnownPackages((0 until 10).map { "com.inst.p$it" }.toSet(), keptData = setOf("com.android.chrome"))
        assertTrue(Leftovers.candidates(out, root, broken, keep = emptySet()).isEmpty())
    }

    @Test
    fun `sizes come from du and a folder du skipped counts as empty`() {
        val cands = listOf("$root/Android/data/com.removed.app" to left, "$root/Android/obb/com.android.chrome" to kept)
        val du = "2048\t$root/Android/data/com.removed.app\n"
        assertEquals(
            listOf(
                JunkItem("$root/Android/data/com.removed.app", 2048 * 1024, left),
                JunkItem("$root/Android/obb/com.android.chrome", 0, kept),
            ),
            Leftovers.sized(du, cands),
        )
    }

    @Test
    fun `deletable only for an app folder right under the storage root in the same state as when found`() {
        val path = "$root/Android/data/com.removed.app"
        assertTrue(Leftovers.deletable(path, left, root, known, keep = emptySet()))
        assertFalse(Leftovers.deletable(path, left, root, KnownPackages(installed + "com.removed.app"), keep = emptySet()))
        assertFalse(Leftovers.deletable(path, left, root, known, keep = setOf("com.removed.app")))
        assertFalse(Leftovers.deletable("$path/files", left, root, known, keep = emptySet()))
        assertFalse(Leftovers.deletable("$root/Download/x/Android/data/com.removed.app", left, root, known, keep = emptySet()))
        assertFalse(Leftovers.deletable(path, left, root, KnownPackages(setOf("com.example.game")), keep = emptySet()))
        val chrome = "$root/Android/data/com.android.chrome"
        assertTrue(Leftovers.deletable(chrome, kept, root, known, keep = emptySet()))
        assertFalse("brought back since the scan", Leftovers.deletable(chrome, kept, root, KnownPackages(installed + "com.android.chrome"), keep = emptySet()))
        assertFalse("kept data is not a plain leftover", Leftovers.deletable(chrome, left, root, known, keep = emptySet()))
    }

    @Test
    fun `a removed dashcam app leaves leftovers, firmware apps never do`() {
        val installed = (1..60).mapTo(HashSet()) { "com.installed.app$it" }
        val out = "/sdcard/Android/data/com.cam.geely\n/sdcard/Android/data/ecarx.gallery\n/sdcard/Android/data/net.easyconn"
        assertEquals(
            listOf("/sdcard/Android/data/com.cam.geely" to JunkCategory.LEFTOVERS),
            Leftovers.candidates(out, "/sdcard", KnownPackages(installed), emptySet()),
        )
    }
}
