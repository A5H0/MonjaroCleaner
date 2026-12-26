package app.mcleaner.ui.diagnostics

import app.mcleaner.core.cpu.RowKey
import app.mcleaner.core.model.AppInfo
import app.mcleaner.core.net.Traffic
import app.mcleaner.core.net.TrafficRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagActionsTest {
    private val self = "app.mcleaner"
    private fun app(pkg: String, system: Boolean = false) = AppInfo(pkg, "L-$pkg", system, isRunning = true, pssKb = null, cacheBytes = null, isFrozen = false)
    private fun stop(app: AppInfo?, running: Boolean = true, wl: Set<String> = emptySet()) = DiagActions.stopButton(app, running, self, wl)

    @Test
    fun `gmc has no button with note`() {
        val b = stop(app(DiagActions.GMC, system = true))
        assertTrue(b is StopButton.Hidden && b.note!!.contains("руле"))
    }

    @Test
    fun `unknown app has no buttons`() = assertEquals(StopButton.Hidden(null), stop(null))

    @Test
    fun `system and car apps hidden`() {
        assertEquals(StopButton.Hidden(null), stop(app("com.android.phone", system = true)))
        assertEquals(StopButton.Hidden(null), stop(app("com.ecarx.xiaoka")))
        assertEquals(StopButton.Hidden(null), stop(app(self)))
    }

    @Test
    fun `not running`() = assertEquals(StopButton.NotRunning, stop(app("ru.yandex.disk"), running = false))

    @Test
    fun `whitelisted asks`() = assertEquals(StopButton.Confirm, stop(app("ru.yandex.disk"), wl = setOf("ru.yandex.disk")))

    @Test
    fun ready() = assertEquals(StopButton.Ready, stop(app("ru.yandex.disk")))

    @Test
    fun `labels for kernel system and native`() {
        val labelOf = { pkg: String -> if (pkg == "ru.yandex.disk") "Диск" else null }
        assertEquals("Ядро системы", DiagLabels.row(RowKey.Kernel, labelOf))
        assertEquals("Система Android", DiagLabels.row(RowKey.AndroidSystem, labelOf))
        assertEquals("Отрисовка экрана", DiagLabels.row(RowKey.Proc("surfaceflinger"), labelOf))
        assertEquals("mystery", DiagLabels.row(RowKey.Proc("mystery"), labelOf))
        assertEquals("Диск", DiagLabels.row(RowKey.App("ru.yandex.disk"), labelOf))
        assertEquals("a.b", DiagLabels.row(RowKey.App("a.b"), labelOf))
    }

    @Test
    fun `traffic labels for shared and special uids`() {
        val labelOf = { pkg: String -> mapOf("a" to "Альфа", "b" to "Бета")[pkg] }
        assertEquals("Система Android и приложения машины", DiagLabels.traffic(TrafficRow(1000, listOf("android", "com.logstas.myregion"), 1), labelOf))
        assertEquals("Удалённые приложения", DiagLabels.traffic(TrafficRow(Traffic.UID_REMOVED, emptyList(), 1), labelOf))
        assertEquals("Раздача интернета", DiagLabels.traffic(TrafficRow(Traffic.UID_TETHERING, emptyList(), 1), labelOf))
        assertEquals("Альфа и ещё 1", DiagLabels.traffic(TrafficRow(10050, listOf("a", "b"), 1), labelOf))
        assertEquals("Бета", DiagLabels.traffic(TrafficRow(10051, listOf("b"), 1), labelOf))
        assertEquals("UID 10052", DiagLabels.traffic(TrafficRow(10052, emptyList(), 1), labelOf))
    }

    @Test
    fun `other system uids are named services`() {
        val none = { _: String -> null }
        assertEquals("Системная служба: DNS", DiagLabels.traffic(TrafficRow(1051, emptyList(), 1), none))
        assertEquals("Системная служба: ядро системы", DiagLabels.traffic(TrafficRow(0, emptyList(), 1), none))
        assertEquals("Системная служба: оболочка (ADB)", DiagLabels.traffic(TrafficRow(2000, emptyList(), 1), none))
        assertEquals("Системная служба (UID 1099)", DiagLabels.traffic(TrafficRow(1099, emptyList(), 1), none))
    }

    @Test
    fun `idle but running app is not shown as stopped`() {
        assertTrue(DiagActions.cpuRunning(inRows = false, app = app("ru.yandex.disk")))
        assertTrue(DiagActions.cpuRunning(inRows = true, app = null))
        assertEquals(false, DiagActions.cpuRunning(inRows = false, app = app("ru.yandex.disk").copy(isRunning = false)))
    }

    @Test
    fun `notes for removed apps tethering and services`() {
        assertEquals("Трафик приложений, которые уже удалены.", DiagLabels.trafficNote(TrafficRow(Traffic.UID_REMOVED, emptyList(), 1)))
        assertEquals("Трафик устройств, которым магнитола раздаёт интернет.", DiagLabels.trafficNote(TrafficRow(Traffic.UID_TETHERING, emptyList(), 1)))
        assertEquals("Это служба Android, а не приложение.", DiagLabels.trafficNote(TrafficRow(1051, emptyList(), 1)))
        assertTrue(DiagLabels.trafficNote(TrafficRow(1000, listOf("android"), 1))!!.startsWith("Android считает трафик"))
        assertEquals(null, DiagLabels.trafficNote(TrafficRow(10050, listOf("a"), 1)))
    }
}
