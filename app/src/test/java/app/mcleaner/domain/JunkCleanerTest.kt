package app.mcleaner.domain

import app.mcleaner.core.junk.JunkCategory
import app.mcleaner.core.junk.JunkItem
import app.mcleaner.core.junk.JunkScanner
import app.mcleaner.core.model.ShellResult
import app.mcleaner.privileged.FakePrivileged
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class JunkCleanerTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val later = System.currentTimeMillis() + 2 * 3_600_000L
    private val whitelist = setOf("ru.yandex.yandexnavi")

    private fun cleaner(fake: FakePrivileged) = JunkCleaner(fake, JunkScanner(now = { later }), root = { tmp.root })

    private fun write(path: String): File =
        File(tmp.root, path).apply { parentFile!!.mkdirs(); writeBytes(ByteArray(10)) }

    @Test
    fun scan_dropsWhitelistedAndCarAppFolders() = runTest {
        write("Android/data/ru.yandex.yandexnavi/files/a.log")
        write("Android/media/com.geely.music/b.log")
        File(tmp.root, "Android/media/ru.yandex.yandexnavi/empty").mkdirs()
        write("Android/data/com.example.game/files/c.log")
        write("Download/d.log")
        val root = tmp.root.path
        val fake = FakePrivileged()
        fake.responses["du -s -k '$root/Android/data'/*/cache 2>/dev/null"] = ShellResult(
            0,
            "2048\t$root/Android/data/com.example.game/cache\n100\t$root/Android/data/ru.yandex.yandexnavi/cache\n",
        )

        val paths = cleaner(fake).scan(whitelist).map { it.path.removePrefix("$root/") }.toSet()

        assertEquals(
            setOf("Android/data/com.example.game/files/c.log", "Download/d.log", "Android/data/com.example.game/cache"),
            paths,
        )
    }

    private val installed = (0 until app.mcleaner.core.junk.Leftovers.MIN_INSTALLED).map { "com.inst.p$it" }.toSet() + "com.example.game"

    /** Android 11+: the app cannot open Android/data, only the shell can. */
    private val hidden: (File) -> List<String>? = { null }

    private fun lsCmd(root: String) = "ls -1d '$root/Android/data'/* '$root/Android/media'/* '$root/Android/obb'/* 2>/dev/null; true"

    @Test
    fun scan_offersFolderOfRemovedAppOnce_sizingOnlyCandidates() = runTest {
        write("Android/data/com.removed.app/files/old.log")
        write("Android/data/com.example.game/files/c.log")
        val root = tmp.root.path
        val fake = FakePrivileged()
        fake.responses[lsCmd(root)] = ShellResult(0, "$root/Android/data/com.removed.app\n$root/Android/data/com.example.game\n")
        fake.responses["du -s -k '$root/Android/data/com.removed.app' 2>/dev/null; true"] = ShellResult(0, "64\t$root/Android/data/com.removed.app\n")
        fake.responses["du -s -k '$root/Android/data'/*/cache 2>/dev/null"] = ShellResult(0, "8\t$root/Android/data/com.removed.app/cache\n")

        val items = JunkCleaner(fake, JunkScanner(now = { later }), root = { tmp.root }, installedPackages = { app.mcleaner.core.junk.KnownPackages(installed) }, listDir = hidden).scan(whitelist)
        val byPath = items.associateBy { it.path.removePrefix("$root/") }

        assertEquals(setOf("Android/data/com.removed.app", "Android/data/com.example.game/files/c.log"), byPath.keys)
        assertEquals(JunkItem("$root/Android/data/com.removed.app", 64 * 1024, JunkCategory.LEFTOVERS), byPath.getValue("Android/data/com.removed.app"))
    }

    @Test
    fun scan_noLeftoversWhenListingTimesOutOrPackagesFail() = runTest {
        val root = tmp.root.path
        val fake = FakePrivileged()
        fake.responses[lsCmd(root)] = ShellResult(124, "$root/Android/data/com.removed.app\n")
        val timedOut = JunkCleaner(fake, JunkScanner(now = { later }), root = { tmp.root }, installedPackages = { app.mcleaner.core.junk.KnownPackages(installed) }, listDir = hidden).scan(whitelist)
        assertTrue(timedOut.none { it.category == JunkCategory.LEFTOVERS })

        fake.responses[lsCmd(root)] = ShellResult(0, "$root/Android/data/com.removed.app\n")
        val broken = JunkCleaner(fake, JunkScanner(now = { later }), root = { tmp.root }, installedPackages = { error("package manager died") }, listDir = hidden).scan(whitelist)
        assertTrue(broken.none { it.category == JunkCategory.LEFTOVERS })
    }

    @Test
    fun delete_leftoverRecursively_onlyWhileAppIsStillRemoved() = runTest {
        val fake = FakePrivileged()
        var now = installed
        val root = tmp.root.path
        val c = JunkCleaner(fake, JunkScanner(now = { later }), root = { tmp.root }, installedPackages = { app.mcleaner.core.junk.KnownPackages(now, keptData = setOf("com.android.chrome")) })
        val gone = JunkItem("$root/Android/data/com.removed.app", 10, JunkCategory.LEFTOVERS)
        val back = JunkItem("$root/Android/obb/com.back.again", 10, JunkCategory.LEFTOVERS)
        val navi = JunkItem("$root/Android/data/ru.yandex.yandexnavi", 10, JunkCategory.LEFTOVERS)
        val outside = JunkItem("/elsewhere/Android/data/com.removed.app", 10, JunkCategory.LEFTOVERS)
        val keptData = JunkItem("$root/Android/data/com.android.chrome", 10, JunkCategory.KEPT_DATA)
        now = installed + "com.back.again"

        val removed = c.delete(listOf(gone, back, navi, outside, keptData), whitelist = whitelist)

        val target = "'$root/Android/data/com.removed.app'"
        val chrome = "'$root/Android/data/com.android.chrome'"
        assertEquals(listOf("[ -d $target ] && rm -rf $target", "[ -d $chrome ] && rm -rf $chrome"), fake.calls)
        assertEquals(2, removed)
    }

    @Test
    fun delete_androidData_viaShell_narrowCommands() = runTest {
        val fake = FakePrivileged()
        fake.responses[JunkCleaner.deleteFilesCommand(listOf("/s/Android/data/com.x.y/files/a.log"))] = ShellResult(0, "/s/Android/data/com.x.y/files/a.log\n")
        val items = listOf(
            JunkItem("/s/Android/data/com.x.y/files/empty", 0, JunkCategory.EMPTY_DIRS),
            JunkItem("/s/Android/data/com.x.y/files/a.log", 10, JunkCategory.LOGS),
            JunkItem("/s/Android/data/com.x.y/cache", 10, JunkCategory.TEMP),
            JunkItem("/s/Android/data/com.geely.radio/cache", 10, JunkCategory.TEMP),
            JunkItem("/s/Android/data/../cache", 10, JunkCategory.TEMP),
        )

        val removed = cleaner(fake).delete(items)

        assertEquals(
            listOf(
                "rmdir '/s/Android/data/com.x.y/files/empty'",
                "rm -rf '/s/Android/data/com.x.y/cache'",
                JunkCleaner.deleteFilesCommand(listOf("/s/Android/data/com.x.y/files/a.log")),
            ),
            fake.calls,
        )
        assertEquals(3, removed)
    }

    @Test
    fun delete_local_onlyEmptyDirsAndPlainFiles() = runTest {
        val empty = File(tmp.root, "empty").apply { mkdirs() }
        val notEmpty = File(tmp.root, "full").apply { mkdirs() }
        write("full/keep.jpg")
        val log = write("x.log")
        val dirAsFile = File(tmp.root, "dir.log").apply { mkdirs() }
        File(dirAsFile, "inner.txt").writeText("x")

        val removed = cleaner(FakePrivileged(available = false)).delete(
            listOf(
                JunkItem(empty.path, 0, JunkCategory.EMPTY_DIRS),
                JunkItem(notEmpty.path, 0, JunkCategory.EMPTY_DIRS),
                JunkItem(log.path, 10, JunkCategory.LOGS),
                JunkItem(dirAsFile.path, 10, JunkCategory.LOGS),
            ),
        )

        assertEquals(2, removed)
        assertFalse(empty.exists())
        assertFalse(log.exists())
        assertTrue(File(notEmpty, "keep.jpg").exists())
        assertTrue(File(dirAsFile, "inner.txt").exists())
    }

    @Test
    fun delete_appCacheWithoutShell_refused() = runTest {
        val fake = FakePrivileged(available = false)
        val removed = cleaner(fake).delete(listOf(JunkItem("/s/Android/data/com.x.y/cache", 10, JunkCategory.TEMP)))
        assertEquals(0, removed)
        assertTrue(fake.calls.isEmpty())
    }

    @Test
    fun scan_keepsCachesOfAppsInUse_andAllAppCachesWhenUnknown() = runTest {
        val root = tmp.root.path
        val fake = FakePrivileged()
        fake.responses["du -s -k '$root/Android/data'/*/cache 2>/dev/null"] = ShellResult(
            0,
            "2048\t$root/Android/data/com.example.game/cache\n100\t$root/Android/data/com.example.player/cache\n",
        )
        val inUse = cleaner(fake).scan(whitelist, inUse = setOf("com.example.player")).map { it.path.removePrefix("$root/") }
        assertEquals(listOf("Android/data/com.example.game/cache"), inUse)
        val unknown = cleaner(fake).scan(whitelist, inUse = null).map { it.path.removePrefix("$root/") }
        assertEquals(emptyList<String>(), unknown)
    }

    @Test
    fun delete_skipsCacheOfAppNowInUse() = runTest {
        val fake = FakePrivileged()
        val items = listOf(JunkItem("/s/Android/data/com.x.y/cache", 10, JunkCategory.TEMP), JunkItem("/s/Android/data/com.z.w/cache", 10, JunkCategory.TEMP))
        assertEquals(1, cleaner(fake).delete(items, inUse = setOf("com.z.w")))
        assertEquals(listOf("rm -rf '/s/Android/data/com.x.y/cache'"), fake.calls)
    }

    @Test
    fun scan_neverOffersMCleanerOrShizukuCache() = runTest {
        val root = tmp.root.path
        val fake = FakePrivileged()
        fake.responses["du -s -k '$root/Android/data'/*/cache 2>/dev/null"] = ShellResult(
            0,
            "10\t$root/Android/data/app.mcleaner/cache\n10\t$root/Android/data/moe.shizuku.privileged.api/cache\n10\t$root/Android/data/com.example.game/cache\n",
        )
        val c = JunkCleaner(fake, JunkScanner(now = { later }), root = { tmp.root }, selfPackage = "app.mcleaner")
        assertEquals(listOf("Android/data/com.example.game/cache"), c.scan(whitelist).map { it.path.removePrefix("$root/") })
        val items = listOf(JunkItem("/s/Android/data/app.mcleaner/cache", 10, JunkCategory.TEMP), JunkItem("/s/Android/data/moe.shizuku.privileged.api/cache", 10, JunkCategory.TEMP))
        assertEquals(0, c.delete(items))
    }

    /** 2026-12-06 the cleanup removed `Android/data/ecarx.launcher3/cache` and with it the icon layout of «4 квадратика». */
    @Test
    fun carLauncherCache_withIconLayout_neverScannedNorDeleted() = runTest {
        listOf("shortCut", "shortCut-wal", "shortCut-shm", "tmp/a.tmp", "logs/b.log").forEach { write("Android/data/ecarx.launcher3/cache/$it") }
        File(tmp.root, "Android/data/ecarx.launcher3/cache/empty").mkdirs()
        val root = tmp.root.path
        val fake = FakePrivileged()
        fake.responses["du -s -k '$root/Android/data'/*/cache 2>/dev/null"] = ShellResult(0, "64\t$root/Android/data/ecarx.launcher3/cache\n")
        // Not in the installed list: still not a leftover.
        fake.responses[lsCmd(root)] = ShellResult(0, "$root/Android/data/ecarx.launcher3\n")
        val c = JunkCleaner(fake, JunkScanner(now = { later }), root = { tmp.root }, installedPackages = { app.mcleaner.core.junk.KnownPackages(installed) })

        val found = c.scan(whitelist, inUse = emptySet()).map { it.path }
        assertTrue(found.toString(), found.none { "ecarx.launcher3" in it })

        val offered = listOf(
            JunkItem("$root/Android/data/ecarx.launcher3/cache", 64, JunkCategory.TEMP),
            JunkItem("$root/Android/data/ecarx.launcher3/cache/shortCut-wal", 10, JunkCategory.TEMP),
            JunkItem("$root/Android/data/ecarx.launcher3/cache/empty", 0, JunkCategory.EMPTY_DIRS),
            JunkItem("$root/Android/data/ecarx.launcher3", 64, JunkCategory.LEFTOVERS),
        )
        assertEquals(0, c.delete(offered, inUse = emptySet()))
        assertTrue(File(tmp.root, "Android/data/ecarx.launcher3/cache/shortCut-wal").exists())
        assertTrue(fake.calls.none { "ecarx.launcher3" in it && ("rm " in it || "rmdir" in it || "-delete" in it) })
    }

    private fun noShizuku(known: app.mcleaner.core.junk.KnownPackages = app.mcleaner.core.junk.KnownPackages(installed)) =
        JunkCleaner(app.mcleaner.privileged.NoPrivileged, JunkScanner(now = { later }), root = { tmp.root }, installedPackages = { known })

    @Test
    fun scan_findsLeftoversWithoutShizuku_whereTheAppCanReadAndroidData() = runTest {
        write("Android/data/com.removed.app/files/a.bin")
        write("Android/data/com.example.game/files/b.bin")
        File(tmp.root, "Android/obb/com.old.game").mkdirs()
        val root = tmp.root.path

        val items = noShizuku().scan(whitelist).associateBy { it.path.removePrefix("$root/") }

        assertEquals(JunkCategory.LEFTOVERS, items.getValue("Android/data/com.removed.app").category)
        assertEquals(1024L, items.getValue("Android/data/com.removed.app").sizeBytes)
        assertEquals(0L, items.getValue("Android/obb/com.old.game").sizeBytes)
        assertTrue("Android/data/com.example.game" !in items)
    }

    @Test
    fun scan_noLeftoversWithoutShizuku_whenTheAppCannotReadTheFolders() = runTest {
        File(tmp.root, "Android/data/com.removed.app").mkdirs()
        val c = JunkCleaner(app.mcleaner.privileged.NoPrivileged, JunkScanner(now = { later }), root = { tmp.root },
            installedPackages = { app.mcleaner.core.junk.KnownPackages(installed) }, listDir = hidden)
        assertTrue(c.scan(whitelist).none { it.category == JunkCategory.LEFTOVERS })
    }

    @Test
    fun delete_leftoverWithoutShizuku_removesTheFolder_butOnlyWhileTheAppIsStillRemoved() = runTest {
        write("Android/data/com.removed.app/files/a.bin")
        write("Android/data/com.back.again/files/b.bin")
        val gone = File(tmp.root, "Android/data/com.removed.app")
        val back = File(tmp.root, "Android/data/com.back.again")
        val c = noShizuku(app.mcleaner.core.junk.KnownPackages(installed + "com.back.again"))

        val removed = c.delete(listOf(JunkItem(gone.path, 10, JunkCategory.LEFTOVERS), JunkItem(back.path, 10, JunkCategory.LEFTOVERS)))

        assertEquals(1, removed)
        assertFalse(gone.exists())
        assertTrue(back.exists())
    }

    @Test
    fun delete_leftover_neverFollowsLinksOutOfTheFolder() = runTest {
        val outside = File(tmp.root, "Download/keep").apply { mkdirs() }
        File(outside, "important.txt").writeBytes(ByteArray(5))
        val gone = File(tmp.root, "Android/data/com.removed.app").apply { mkdirs() }
        java.nio.file.Files.createSymbolicLink(File(gone, "link").toPath(), outside.toPath())

        assertEquals(1, noShizuku().delete(listOf(JunkItem(gone.path, 0, JunkCategory.LEFTOVERS))))

        assertFalse(gone.exists())
        assertTrue(File(outside, "important.txt").exists())
    }

    @Test
    fun scan_showsWhitelistedLeftoverFlagged_andItIsDeletedOnlyWhenPickedAsSuch() = runTest {
        write("Android/data/ru.yandex.yandexnavi/files/maps.bin")
        write("Android/data/com.removed.app/files/a.bin")
        val c = noShizuku()

        val items = c.scan(whitelist).filter { it.category == JunkCategory.LEFTOVERS }.associateBy { File(it.path).name }

        assertEquals(setOf("ru.yandex.yandexnavi", "com.removed.app"), items.keys)
        assertTrue(items.getValue("ru.yandex.yandexnavi").whitelisted)
        assertFalse(items.getValue("com.removed.app").whitelisted)
        // A stale, unflagged item of a whitelisted app is still refused.
        val stale = items.getValue("ru.yandex.yandexnavi").copy(whitelisted = false)
        assertEquals(0, c.delete(listOf(stale), whitelist = whitelist))
        assertEquals(1, c.delete(listOf(items.getValue("ru.yandex.yandexnavi")), whitelist = whitelist))
        assertFalse(File(tmp.root, "Android/data/ru.yandex.yandexnavi").exists())
    }
}
