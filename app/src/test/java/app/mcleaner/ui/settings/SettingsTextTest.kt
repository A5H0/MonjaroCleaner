package app.mcleaner.ui.settings

import app.mcleaner.core.access.AccessState
import app.mcleaner.core.access.AdbState
import app.mcleaner.core.access.RootState
import app.mcleaner.core.i18n.Language
import app.mcleaner.core.junk.AutoCleanFrequency
import app.mcleaner.data.Settings
import app.mcleaner.data.ThemeMode
import app.mcleaner.privileged.ShizukuState
import app.mcleaner.ui.common.Summary
import app.mcleaner.ui.common.Tone
import app.mcleaner.ui.common.titleInside
import org.junit.Assert.assertEquals
import org.junit.Test

class SettingsTextTest {
    private val off = Settings(emptySet(), autoBoost = false, stopGoogle = false, frozen = emptySet(), lastAutoBoostMs = null, keepRunning = false)

    @Test
    fun `full mode is green when it works and orange when it does not`() {
        assertEquals(Summary("root включён", Tone.GOOD), SettingsText.access(AccessState(RootState.READY, ShizukuState.NOT_INSTALLED)))
        assertEquals(Summary("Shizuku активен", Tone.GOOD), SettingsText.access(AccessState(RootState.NO_SU, ShizukuState.READY)))
        assertEquals(Summary("Shizuku не запущен", Tone.WARN), SettingsText.access(AccessState(RootState.NO_SU, ShizukuState.NOT_RUNNING)))
    }

    @Test
    fun `full mode over ADB`() {
        fun access(s: AdbState) = SettingsText.access(AccessState(RootState.NO_SU, ShizukuState.NOT_INSTALLED, s))
        assertEquals(Summary("подключено", Tone.GOOD), access(AdbState.ROOT))
        assertEquals(Summary("подключено", Tone.GOOD), access(AdbState.SHELL))
        assertEquals(Summary("не подключено", Tone.WARN), access(AdbState.OFF))
        assertEquals("ADB: не подключено", AccessState(RootState.NO_SU, ShizukuState.NOT_INSTALLED, AdbState.OFF).titleInside())
    }

    @Test
    fun `every ADB state is explained in Arabic`() {
        app.mcleaner.core.i18n.Lang.current = Language.AR
        try {
            AdbState.entries.forEach { s ->
                val text = AdbText.explain(s, null)
                val names = listOf("MCleaner", "MConfig+", "ADB", "USB")
                assertEquals(text, false, names.fold(text) { t, n -> t.replace(n, "") }.contains(Regex("[A-Za-z]")))
            }
        } finally {
            app.mcleaner.core.i18n.Lang.current = Language.RU
        }
    }

    @Test
    fun `missing permissions are counted`() {
        assertEquals(Summary("всё выдано"), SettingsText.permissions(0))
        assertEquals(Summary("не хватает 2", Tone.WARN), SettingsText.permissions(2))
    }

    @Test
    fun `theme and language`() {
        assertEquals(Summary("тёмная, русский"), SettingsText.appearance(ThemeMode.DARK, Language.RU))
        assertEquals(Summary("как в системе, English"), SettingsText.appearance(ThemeMode.SYSTEM, Language.EN))
        assertEquals(Summary("как в системе, العربية"), SettingsText.appearance(ThemeMode.SYSTEM, Language.AR))
    }

    @Test
    fun `background work`() {
        assertEquals(Summary("выключена"), SettingsText.background(off, missedStart = true))
        assertEquals(Summary("включена"), SettingsText.background(off.copy(keepRunning = true), missedStart = false))
        assertEquals(Summary("не запустилась сама", Tone.WARN), SettingsText.background(off.copy(keepRunning = true), missedStart = true))
    }

    @Test
    fun `when boost runs by itself`() {
        assertEquals(Summary("выключено"), SettingsText.boost(off, full = false))
        assertEquals(Summary("после включения"), SettingsText.boost(off.copy(autoBoost = true), full = true))
        assertEquals(Summary("каждые 15 мин"), SettingsText.boost(off.copy(scheduleMinutes = 15), full = true))
        assertEquals(Summary("после включения и каждые 30 мин"), SettingsText.boost(off.copy(autoBoost = true, scheduleMinutes = 30), full = true))
    }

    @Test
    fun `what is on but waits for the full mode is orange`() {
        assertEquals(Summary("ждёт полный режим", Tone.WARN), SettingsText.boost(off.copy(autoBoost = true), full = false))
        assertEquals(Summary("ждёт полный режим", Tone.WARN), SettingsText.clean(off.copy(autoClean = AutoCleanFrequency.WEEKLY), full = false))
    }

    @Test
    fun `how often junk is cleaned`() {
        assertEquals(Summary("выключена"), SettingsText.clean(off, full = true))
        assertEquals(Summary("раз в неделю"), SettingsText.clean(off.copy(autoClean = AutoCleanFrequency.WEEKLY), full = true))
    }

    /** Background work, boost after start, boost on schedule, the memory warning, the cleanup. */
    @Test
    fun `automation counts what is on`() {
        assertEquals(Summary("включено 0 из 5"), SettingsText.automation(off, full = true, missedStart = false))
        val on = off.copy(keepRunning = true, autoBoost = true, scheduleMinutes = 15, lowMemoryAlert = true, autoClean = AutoCleanFrequency.DAILY)
        assertEquals(Summary("включено 5 из 5"), SettingsText.automation(on, full = true, missedStart = false))
    }

    @Test
    fun `automation is orange when something inside is`() {
        val on = off.copy(keepRunning = true, autoBoost = true)
        assertEquals(Tone.WARN, SettingsText.automation(on, full = false, missedStart = false).tone)
        assertEquals(Tone.WARN, SettingsText.automation(on, full = true, missedStart = true).tone)
    }

    @Test
    fun `lists by their size`() {
        assertEquals(Summary("8 приложений"), SettingsText.apps(8))
        assertEquals(Summary("пусто"), SettingsText.apps(0))
    }
}
