package app.mcleaner.core.update

import app.mcleaner.core.junk.ExcludedFolders
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsBackupExtrasTest {
    private val base = BackupData(whitelist = setOf("a.b"), frozen = emptySet(), autoBoost = false, stopGoogle = false)

    @Test
    fun `language and theme survive a round trip`() {
        val d = base.copy(language = "EN", theme = "DARK")
        assertEquals(d, SettingsBackup.decode(SettingsBackup.encode(d)))
    }

    @Test
    fun `older files read without language and theme`() {
        val d = SettingsBackup.decode("""{"format":1,"whitelist":["a.b"]}""")!!
        assertNull(d.language)
        assertNull(d.theme)
    }

    @Test
    fun `unknown language or theme are dropped`() {
        val d = SettingsBackup.decode("""{"format":1,"whitelist":[],"language":"XX","theme":"PINK"}""")!!
        assertNull(d.language)
        assertNull(d.theme)
    }

    /** Files from 1.12.0–1.12.2 carry «Проверка без папки» records: they still load, the records are ignored. */
    @Test
    fun `files with folder tests from 1_12 still load`() {
        val text = """{"format":1,"whitelist":["a.b"],"theme":"DARK",
            "folderTests":[{"package":"com.x","original":"/sdcard/com.x","backup":"/sdcard/com.x.mcleaner-bak-20261208-214000","startedAt":1000}]}"""
        val d = SettingsBackup.decode(text)!!
        assertEquals(base.copy(theme = "DARK"), d)
        assertFalse("folderTests" in SettingsBackup.encode(d))
    }

    @Test
    fun `excluded folders survive a round trip`() {
        val d = base.copy(excludedFolders = setOf("/storage/emulated/0/Download", "/storage/emulated/0/DCIM"))
        assertEquals(d, SettingsBackup.decode(SettingsBackup.encode(d)))
    }

    @Test
    fun `older files read without excluded folders`() {
        assertEquals(emptySet<String>(), SettingsBackup.decode("""{"format":1,"whitelist":["a.b"]}""")!!.excludedFolders)
    }

    @Test
    fun `a foreign file cannot push unusable or too many folders`() {
        val many = (0 until 150).joinToString(",") { "\"/s/f$it\"" }
        val d = SettingsBackup.decode("""{"format":1,"whitelist":[],"excludedFolders":["/s/ok","relative","/s/../x",7,"/s/ok/",$many]}""")!!
        assertEquals(ExcludedFolders.MAX, d.excludedFolders.size)
        assertTrue("/s/ok" in d.excludedFolders)
        assertFalse(d.excludedFolders.any { "relative" in it || ".." in it })
    }
}
