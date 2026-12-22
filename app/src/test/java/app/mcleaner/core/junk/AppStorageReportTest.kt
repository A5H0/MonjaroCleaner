package app.mcleaner.core.junk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AppStorageReportTest {
    private val mb = 1024L * 1024

    private fun row(pkg: String, cache: Long?, ext: Long? = null, data: Long? = null, system: Boolean = false) =
        AppStorageRow(pkg, pkg, system, cache, ext, data, appBytes = null)

    private fun appLines(text: String) = text.lines().dropWhile { !it.startsWith("Columns") }.drop(1).filter { it.isNotBlank() }

    @Test
    fun `apps sorted by cache with car and whitelist apps marked`() {
        val text = AppStorageReport.exportText(
            listOf(
                row("com.example.game", 10 * mb),
                row("com.ecarx.map", 50 * mb, system = true),
                row("ru.yandex.yandexnavi", 30 * mb),
            ),
            whitelist = setOf("ru.yandex.yandexnavi"),
        )
        val lines = appLines(text)
        assertEquals(3, lines.size)
        assertTrue(lines[0], lines[0].contains("com.ecarx.map") && lines[0].contains("[system, car]"))
        assertTrue(lines[1], lines[1].contains("ru.yandex.yandexnavi") && lines[1].contains("[whitelist]"))
        assertTrue(lines[2], lines[2].contains("com.example.game") && lines[2].startsWith("10240 "))
        assertTrue(text, text.contains("Cache total: 92160 KB; car apps 51200 KB; whitelist 30720 KB"))
    }

    @Test
    fun `external cache counts when it is bigger than the system figure`() {
        val text = AppStorageReport.exportText(
            listOf(row("com.a.small", 1 * mb), row("com.b.external", 0, ext = 5 * mb)),
            whitelist = emptySet(),
        )
        val lines = appLines(text)
        assertTrue(lines[0], lines[0].contains("com.b.external"))
        assertTrue(text, text.contains("Cache total: 6144 KB"))
    }

    @Test
    fun `apps without stats show a dash and go last`() {
        val text = AppStorageReport.exportText(
            listOf(row("com.a.unknown", null), row("com.b.known", 0)),
            whitelist = emptySet(),
        )
        val lines = appLines(text)
        assertTrue(lines[0], lines[0].contains("com.b.known"))
        assertTrue(lines[1], lines[1].startsWith("- ") && lines[1].contains("com.a.unknown"))
    }

    @Test
    fun `ecarx apps without the com prefix and the dashcam app are marked as car apps`() {
        val lines = appLines(AppStorageReport.exportText(listOf(row("ecarx.xsf.widget", 2 * mb, system = true), row("com.cam.geely", 1 * mb)), emptySet()))
        assertTrue(lines[0], lines[0].contains("ecarx.xsf.widget [system, car]"))
        assertTrue(lines[1], lines[1].contains("com.cam.geely [car]"))
    }
}
