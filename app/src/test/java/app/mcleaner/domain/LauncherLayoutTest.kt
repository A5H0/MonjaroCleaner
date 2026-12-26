package app.mcleaner.domain

import app.mcleaner.core.launcher.BaseApp
import app.mcleaner.core.launcher.BaseTitle
import app.mcleaner.core.launcher.Cdu
import app.mcleaner.core.launcher.LauncherOutput
import app.mcleaner.core.launcher.LauncherPaths
import app.mcleaner.core.launcher.LauncherRead
import app.mcleaner.core.launcher.LayoutCopy
import app.mcleaner.core.launcher.PaneItem
import app.mcleaner.core.launcher.Place
import app.mcleaner.core.model.ShellResult
import app.mcleaner.privileged.Privileged
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LauncherLayoutTest {
    private val p = LauncherPaths()

    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

    private fun text(s: String) = hex(s.toByteArray())

    /** A launcher with these files: answers the read, stop, write and base scripts like the car would. */
    private inner class Car(
        files: Map<String, PaneItem>,
        var saveOk: Boolean = true,
        var stopOk: Boolean = true,
        /** The window comes back after every stop and writes this back over what was written. */
        var putsBack: Map<String, ByteArray>? = null,
    ) : Privileged {
        val disk = files.mapValues { Cdu.encode(it.value) }.toMutableMap()
        val calls = mutableListOf<String>()
        /** The files of the copy, when they are not those of the car. */
        var copy: Map<String, PaneItem> = emptyMap()
        var titles: List<String> = emptyList()
        val writes = mutableListOf<String>()
        var restored = false
        override val isAvailable = true
        override suspend fun deleteCache(packageName: String, userId: Int) = false

        override suspend fun exec(command: String): ShellResult {
            calls += when (command) {
                LauncherLayout.readCommand(p) -> "read"
                LauncherLayout.saveCommand(p, LayoutCopy.BEFORE_APPLY) -> "save"
                LauncherLayout.restoreCommand(p, LayoutCopy.BEFORE_APPLY) -> "restore"
                LauncherLayout.copyFilesCommand(p, LayoutCopy.BEFORE_APPLY) -> "copy"
                LauncherLayout.stopCommand(p) -> "stop"
                else -> when {
                    command.contains("printf") || command.contains("echo 'write done'") -> "write"
                    command.contains("delete from favorites") -> "base"
                    else -> "other"
                }
            }
            return when (calls.last()) {
                "read" -> ShellResult(0, readOut())
                "save" -> ShellResult(0, if (saveOk) "save ok ${disk.size}\n" else "save failed copy\n")
                "restore" -> { restored = true; ShellResult(0, "restore ok ${disk.size}\n") }
                "copy" -> ShellResult(0, copy.entries.joinToString("") { (n, i) -> "F $n ${hex(Cdu.encode(i))}\n" } + "end\n")
                "stop" -> { putsBack?.let { disk.putAll(it) }; ShellResult(0, if (stopOk) "stop ok\n" else "stop failed\n") }
                "base" -> ShellResult(0, "db removed 34291 kept 42\n")
                "write" -> { writes += command; simulateWrite(command); ShellResult(0, "write done\n") }
                else -> ShellResult(1, "")
            }
        }

        /** Applies `printf '<octal>' > "$c"/'<name>'` and `rm -f "$c"/'<name>'` lines to [disk]. */
        private fun simulateWrite(command: String) {
            Regex("""printf '([\\0-7]+)' > "\${'$'}c"/'(cdu_pa_-?\d+)'""").findAll(command).forEach { m ->
                val bytes = m.groupValues[1].split('\\').filter { it.isNotEmpty() }.map { it.toInt(8).toByte() }.toByteArray()
                disk[m.groupValues[2]] = bytes
            }
            Regex("""rm -f "\${'$'}c"/'(cdu_pa_-?\d+)'""").findAll(command).forEach { disk.remove(it.groupValues[1]) }
        }

        fun readOut() = buildString {
            disk.forEach { (n, b) -> append("F $n ${hex(b)}\n") }
            append("P \n")
            append("S|1|0\nS|2|1\n")
            append("M|${text("Телефон")}|${text("#Intent;action=android.intent.action.MAIN;component=com.ecarx.btphone/.ui.MainActivity;l.profile=0;end")}\n")
            titles.forEachIndexed { i, t -> append("K|${text(t)}|${34300 + i}|1|1\n") }
            append("N|34333|34364|42\nend\n")
        }
    }

    private val phone = PaneItem("Телефон", 1, 0, 0)
    private val gmc = PaneItem("GMC", 1, 5, 1)
    private val shizuku = PaneItem("Shizuku", 2, 4, 0)
    private val files = mapOf("cdu_pa_77090126" to phone, "cdu_pa_70685" to gmc, "cdu_pa_-568454023" to shizuku)

    @Test
    fun `reads the files, the window's process and the base`() {
        val out = Car(files).readOut().replace("P \n", "P 17881\n")
        val r = LauncherOutput.read(out) as LauncherRead.Ok
        assertEquals(files, r.files.items)
        assertEquals(listOf(1L, 2L), r.files.screenOrder)
        assertEquals(listOf(BaseApp("Телефон", "com.ecarx.btphone/com.ecarx.btphone.ui.MainActivity")), r.files.apps)
        assertEquals(17881, r.files.appsvrPid)
        assertEquals(34333 - 42, r.files.oldCopies)
        assertEquals(34364L, r.files.baseMaxId)
    }

    @Test
    fun `old copies are worth a word only when many piled up`() {
        val f = (LauncherOutput.read(Car(files).readOut()) as LauncherRead.Ok).files
        assertTrue(f.manyOldCopies)
        // Every opening of the window adds one copy: a few of them do not slow it down.
        assertFalse(f.copy(baseRows = 42 * 21, baseKept = 42).manyOldCopies)
        assertTrue(f.copy(baseRows = 42 * 22, baseKept = 42).manyOldCopies)
        assertFalse(f.copy(baseRows = null, baseKept = null).manyOldCopies)
    }

    @Test
    fun `reading without root, without the launcher, or cut short`() {
        assertEquals(LauncherRead.NoRoot, LauncherOutput.read("noroot\n"))
        assertEquals(LauncherRead.NoLauncher, LauncherOutput.read("nolauncher\n"))
        assertTrue(LauncherOutput.read("F cdu_pa_1 00\n") is LauncherRead.Failed)
        // No base, no sqlite3: the files alone.
        val r = LauncherOutput.read("F cdu_pa_70685 ${hex(Cdu.encode(gmc))}\nF cdu_pa_5 0102\nF ../x 00\nP \nnodb\nend\n") as LauncherRead.Ok
        assertEquals(mapOf("cdu_pa_70685" to gmc), r.files.items)
        assertEquals(listOf("cdu_pa_5"), r.files.broken)
        assertNull(r.files.oldCopies)
        assertNull(r.files.appsvrPid)
    }

    @Test
    fun `crashes of the window's process from the crash log`() {
        val out = "P \nC 1766590654.533\nC 1766590700.000\nC junk\nend"
        assertEquals(listOf(1_766_590_654_533L, 1_766_590_700_000L), LauncherOutput.crashes(out))
        val cmd = LauncherLayout.lookCommand(LauncherPaths(), 1)
        assertTrue(cmd.contains("logcat -b crash -d -v epoch"))
        assertTrue(cmd.contains("'Process: ecarx.launcher3:appsvr,'"))
    }

    @Test
    fun `intent components and rows`() {
        assertEquals("ecarx.settings/ecarx.settings.setting.SysSettingActivity", LauncherOutput.component("#Intent;component=ecarx.settings/.setting.SysSettingActivity;end"))
        assertEquals("com.ecarx.apa/com.ecarx.xcapa.MainApaActivity", LauncherOutput.component("#Intent;component=com.ecarx.apa/com.ecarx.xcapa.MainApaActivity;end"))
        assertNull(LauncherOutput.component("#Intent;action=x;end"))
        assertEquals(mapOf("GMC" to Place(6, 2, 0)), LauncherOutput.rows("R|${text("GMC")}|6|2|0\nR|zz|1|1|1\nend\n"))
    }

    @Test
    fun `apply copies first, stops only the window, writes, cleans the base, checks`() = runTest {
        val car = Car(files)
        val r = LauncherLayout(car).apply(
            mapOf("cdu_pa_77090126" to Place(1, 0, 0), "cdu_pa_70685" to Place(2, 0, 0)),
            remove = setOf("cdu_pa_-568454023"),
            now = 5,
        ) as ApplyResult.Applied
        assertEquals(listOf("read", "save", "stop", "write", "stop", "base", "stop", "read"), car.calls)
        assertEquals(PaneItem("GMC", 2, 0, 0), Cdu.decode(car.disk.getValue("cdu_pa_70685")))
        assertFalse("cdu_pa_-568454023" in car.disk)
        assertEquals(BaseCleanup.REMOVED, r.base)
        assertEquals(34291, r.removedRows)
        assertEquals(mapOf("cdu_pa_77090126" to Place(1, 0, 0), "cdu_pa_70685" to Place(2, 0, 0)), r.layout.files)
        assertEquals(mapOf("cdu_pa_77090126" to "Телефон", "cdu_pa_70685" to "GMC"), r.layout.titles)
        assertEquals(34364L, r.layout.baseMaxId)
        assertEquals(5L, r.layout.at)
    }

    @Test
    fun `apply writes only the files whose place changes`() = runTest {
        val car = Car(files)
        LauncherLayout(car).apply(mapOf("cdu_pa_77090126" to Place(1, 0, 0), "cdu_pa_70685" to Place(2, 0, 0)), emptySet())
        assertEquals(
            listOf(LauncherLayout.writeCommand(p, mapOf("cdu_pa_70685" to Cdu.encode(PaneItem("GMC", 2, 0, 0))), emptySet())),
            car.writes,
        )
    }

    @Test
    fun `without a copy nothing is stopped, without a stop nothing is written`() = runTest {
        val noCopy = Car(files, saveOk = false)
        assertEquals(ApplyResult.NotStarted("save"), LauncherLayout(noCopy).apply(mapOf("cdu_pa_70685" to Place(2, 0, 0)), emptySet()))
        assertEquals(listOf("read", "save"), noCopy.calls)
        val noStop = Car(files, stopOk = false)
        assertEquals(ApplyResult.NotStarted("stop"), LauncherLayout(noStop).apply(mapOf("cdu_pa_70685" to Place(2, 0, 0)), emptySet()))
        assertEquals(listOf("read", "save", "stop"), noStop.calls)
    }

    @Test
    fun `files that changed since they were read are not written`() = runTest {
        val car = Car(files)
        assertEquals(ApplyResult.NotStarted("changed"), LauncherLayout(car).apply(mapOf("cdu_pa_999" to Place(2, 0, 0)), emptySet()))
        assertEquals(listOf("read"), car.calls)
    }

    @Test
    fun `when the window keeps putting its order back the copy goes back`() = runTest {
        val car = Car(files, putsBack = mapOf("cdu_pa_70685" to Cdu.encode(gmc)))
        val r = LauncherLayout(car).apply(mapOf("cdu_pa_70685" to Place(2, 0, 0)), emptySet())
        assertEquals(ApplyResult.RolledBack("write", restored = true), r)
        assertEquals("restore", car.calls.last())
        // Written twice before giving up.
        assertEquals(2, car.calls.count { it == "write" })
    }

    @Test
    fun `only the window's process is stopped, by kill, and never the launcher or anything else`() {
        val scripts = listOf(
            LauncherLayout.readCommand(p), LauncherLayout.stopCommand(p), LauncherLayout.saveCommand(p, LayoutCopy.SAVED),
            LauncherLayout.restoreCommand(p, LayoutCopy.SAVED), LauncherLayout.cleanBaseCommand(p, 20), LauncherLayout.lookCommand(p, 1),
            LauncherLayout.writeCommand(p, mapOf("cdu_pa_1" to byteArrayOf(1)), setOf("cdu_pa_2")),
        )
        for (s in scripts) {
            assertFalse(s, s.contains("force-stop"))
            assertFalse(s, s.contains("killall") || s.contains("pkill") || s.contains("kill -9"))
            assertFalse(s, s.contains("com.logstas"))
            assertFalse(s, s.contains(" am ") || s.contains("pm "))
            // The process is matched by its whole name: never ecarx.launcher3 itself.
            assertTrue(s, s.contains("if [ \"\$n\" = 'ecarx.launcher3:appsvr' ]"))
        }
        assertTrue(LauncherLayout.stopCommand(p).contains("kill \"\$a\""))
    }

    @Test
    fun `the copy is made beside the old one and renamed over it only when whole`() {
        val s = LauncherLayout.saveCommand(p, LayoutCopy.SAVED)
        assertTrue(s.contains("s=\"\$k/saved\"; t=\"\$s.new\""))
        assertTrue(s.contains("cp -p \"\$f\" \"\$t/cacheUtils/\" && cmp -s"))
        // SQLite's own backup: consistent while the window runs.
        assertTrue(s.contains("q \".backup '\$t/databases/launcher_app.db'\""))
        assertTrue(s.indexOf("echo \"save ok") > s.indexOf("mv \"\$t\" \"\$s\""))
        assertTrue(s.contains("'/data/local/tmp/mcleaner-launcher'"))
        assertTrue(LauncherLayout.saveCommand(p, LayoutCopy.BEFORE_APPLY).contains("\$k/before-apply"))
    }

    @Test
    fun `the copy goes back with the window stopped, the base without a stale log beside it`() {
        val s = LauncherLayout.restoreCommand(p, LayoutCopy.SAVED)
        val stop = s.indexOf("stop || {")
        assertTrue(stop > 0)
        assertTrue(stop < s.indexOf("rm -f \"\$f\""))
        assertTrue(stop < s.indexOf("cp -p \"\$f\" \"\$c/.\$m.mcleaner\""))
        // Beside, renamed over, compared.
        assertTrue(s.contains("mv -f \"\$c/.\$m.mcleaner\" \"\$c/\$m\" && cmp -s \"\$f\" \"\$c/\$m\""))
        assertTrue(s.indexOf("rm -f \"\$db-wal\" \"\$db-shm\"") < s.indexOf("mv -f \"\$db.mcleaner\" \"\$db\""))
        assertTrue(s.contains("chown \"\$o\" \"\$db.mcleaner\""))
        // Stopped again at the end, then the verdict.
        assertTrue(s.lastIndexOf("\nstop\n") > s.indexOf("mv -f \"\$db.mcleaner\""))
    }

    @Test
    fun `files are written in place and never made`() {
        val s = LauncherLayout.writeCommand(p, mapOf("cdu_pa_70685" to byteArrayOf(3, 0, 0x47)), setOf("cdu_pa_-568454023"))
        assertTrue(s.contains("if [ -f \"\$c\"/'cdu_pa_70685' ]; then printf '\\003\\000\\107' > \"\$c\"/'cdu_pa_70685'"))
        assertTrue(s.contains("else echo 'write missing cdu_pa_70685'; fi"))
        assertTrue(s.contains("rm -f \"\$c\"/'cdu_pa_-568454023'"))
        assertTrue(s.trimEnd().endsWith("echo 'write done'"))
    }

    @Test
    fun `the base keeps its newest copy and is cleaned only while the window is stopped`() {
        val s = LauncherLayout.cleanBaseCommand(p, 21)
        assertTrue(s.contains("if [ -n \"\$(pids)\" ]; then echo 'db failed running'"))
        assertTrue(s.contains("-lt 21 ]"))
        assertTrue(s.contains("delete from favorites where container=-102 and _id <= (${LauncherLayout.OLD_MAX})"))
        // Files SQLite makes beside the base as root go back to the base's owner.
        assertTrue(s.contains("chown \"\$o\" \"\$x\""))
    }

    @Test
    fun `copy results`() {
        assertEquals(CopyResult(true, 43), LauncherLayout.parseCopy("save ok 43\n", "save"))
        assertEquals(CopyResult(false, why = "copy"), LauncherLayout.parseCopy("save failed copy\n", "save"))
        assertEquals(CopyResult(false, why = "output"), LauncherLayout.parseCopy("", "restore"))
        assertEquals(
            mapOf(LayoutCopy.SAVED to 1798110000L),
            LauncherLayout.parseCopies("T saved 1798110000\nT before-apply x\nT other 5\nend\n"),
        )
    }

    @Test
    fun `a copy with an icon outside its page is not put back`() = runTest {
        val wide = PaneItem("GMC", 1, 6, 0)
        val car = Car(files).apply { copy = files + ("cdu_pa_70685" to wide); titles = listOf("Телефон", "GMC") }
        assertEquals(CopyResult(false, why = "bounds"), LauncherLayout(car).restore(LayoutCopy.BEFORE_APPLY))
        assertFalse(car.restored)
        // A file the launcher does not show harms nothing.
        val old = Car(files).apply { copy = files + ("cdu_pa_70685" to wide); titles = listOf("Телефон") }
        assertTrue(LauncherLayout(old).restore(LayoutCopy.BEFORE_APPLY).ok)
        assertTrue(LauncherLayout(Car(files).apply { copy = files }).restore(LayoutCopy.BEFORE_APPLY).ok)
    }

    @Test
    fun `files of icons not shown move aside and are not checked`() = runTest {
        val car = Car(files)
        val r = LauncherLayout(car).apply(
            mapOf("cdu_pa_77090126" to Place(1, 0, 0), "cdu_pa_70685" to Place(1, 1, 0)), emptySet(),
            aside = mapOf("cdu_pa_-568454023" to Place(1, 2, 0), "cdu_pa_5" to Place(1, 3, 0)),
        ) as ApplyResult.Applied
        assertEquals(PaneItem("Shizuku", 1, 2, 0), Cdu.decode(car.disk.getValue("cdu_pa_-568454023")))
        assertEquals(setOf("cdu_pa_77090126", "cdu_pa_70685"), r.layout.files.keys)
    }

    @Test
    fun `titles of the base and those of two apps`() {
        val out = Car(files).readOut().replace("N|", "K|${text("Maps")}|34363|2|2\nK|${text("Old")}|7|0|0\nN|")
        val f = (LauncherOutput.read(out) as LauncherRead.Ok).files
        assertEquals(listOf(BaseTitle("Maps", 34363, 2, 2), BaseTitle("Old", 7, 0, 0)), f.titles)
        assertEquals(setOf("Maps"), f.sharedTitles)
    }
}
