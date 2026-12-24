package app.mcleaner.core.launcher

import app.mcleaner.core.launcher.UsageScore.Front
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UsageScoreTest {
    private val events = sequenceOf(
        Front("ecarx.launcher3", "ecarx.launcher3.AppPane"),
        Front("ru.yandex.yandexnavi", "ru.yandex.yandexnavi.core.NavigatorActivity"),
        // Inside the same activity again: no new opening.
        Front("ru.yandex.yandexnavi", "ru.yandex.yandexnavi.core.NavigatorActivity"),
        Front("ecarx.launcher3", "ecarx.launcher3.AppPane"),
        Front("ecarx.settings", "ecarx.settings.setting.SysSettingActivity"),
        // From «Система» to «Автомобиль»: one package, but the other icon was opened.
        Front("ecarx.settings", "ecarx.settings.setting.CarSettingActivity"),
        Front("ru.yandex.yandexnavi", "ru.yandex.yandexnavi.core.NavigatorActivity"),
        Front("ru.vk.store", "ru.vk.store.MainActivity"),
    )

    @Test
    fun `an opening is another app coming to the front, or another activity of the same app`() {
        val l = UsageScore.launches(events)
        assertEquals(2, l.byPackage["ru.yandex.yandexnavi"])
        assertEquals(2, l.byComponent["ru.yandex.yandexnavi/ru.yandex.yandexnavi.core.NavigatorActivity"])
        assertEquals(1, l.byPackage["ecarx.settings"])
        assertEquals(1, l.byComponent["ecarx.settings/ecarx.settings.setting.SysSettingActivity"])
        assertEquals(1, l.byComponent["ecarx.settings/ecarx.settings.setting.CarSettingActivity"])
        assertEquals(2, l.byPackage["ecarx.launcher3"])
    }

    @Test
    fun `scores go by the icon's own activity, else by its package, time in front only breaks ties`() {
        val l = UsageScore.launches(events)
        val s = UsageScore.scores(
            mapOf(
                "navi" to "ru.yandex.yandexnavi/ru.yandex.yandexnavi.core.NavigatorActivity",
                "sys" to "ecarx.settings/ecarx.settings.setting.SysSettingActivity",
                // RuStore's icon is an alias: the events name the real activity, so the package counts.
                "store" to "ru.vk.store/ru.vk.store.DefaultIconAlias",
                "unknown" to null,
                "never" to "com.example/com.example.Main",
            ),
            l,
            foregroundMs = mapOf("ru.vk.store" to 1000L, "ecarx.settings" to 10L),
        )
        assertEquals(2.0, s.getValue("navi"), 0.0)
        assertEquals(0.0, s.getValue("unknown"), 0.0)
        assertEquals(0.0, s.getValue("never"), 0.0)
        assertTrue(s.getValue("store") > s.getValue("sys"))
        assertTrue(s.getValue("store") < 2.0)
        assertTrue(s.getValue("sys") > 1.0)
    }
}
