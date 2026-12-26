package app.mcleaner.ui.settings

import app.mcleaner.core.access.AccessState
import app.mcleaner.core.i18n.Language
import app.mcleaner.core.i18n.count
import app.mcleaner.core.i18n.tr
import app.mcleaner.core.junk.AutoCleanFrequency
import app.mcleaner.data.Settings
import app.mcleaner.data.ThemeMode
import app.mcleaner.ui.common.Summary
import app.mcleaner.ui.common.Tone
import app.mcleaner.ui.common.title

/** What each submenu of «Настройки» says on its heading. */
object SettingsText {
    fun access(s: AccessState) = Summary(
        (s.adb?.title() ?: s.title()).let { if (it.startsWith("Shizuku")) it else it.replaceFirstChar { c -> c.lowercase() } },
        if (s.ready) Tone.GOOD else Tone.WARN,
    )

    fun permissions(missing: Int) =
        if (missing == 0) Summary(tr("всё выдано", "all granted")) else Summary(tr("не хватает $missing", "$missing missing"), Tone.WARN)

    fun appearance(theme: ThemeMode, language: Language) = Summary(theme.label.lowercase() + ", " + when (language) { Language.RU -> "русский"; Language.EN -> "English"; Language.AR -> "العربية" })

    /** [missedStart]: the firmware did not start MCleaner this time. */
    fun background(s: Settings, missedStart: Boolean) = when {
        !s.keepRunning -> Summary(tr("выключена", "off"))
        missedStart -> Summary(tr("не запустилась сама", "did not start by itself"), Tone.WARN)
        else -> Summary(tr("включена", "on"))
    }

    fun boost(s: Settings, full: Boolean): Summary {
        val every = s.scheduleMinutes
        return when {
            !s.autoBoost && every == 0 -> Summary(tr("выключено", "off"))
            !full -> waiting()
            every == 0 -> Summary(tr("после включения", "after start"))
            !s.autoBoost -> Summary(tr("каждые $every мин", "every $every min"))
            else -> Summary(tr("после включения и каждые $every мин", "after start and every $every min"))
        }
    }

    fun clean(s: Settings, full: Boolean) = when {
        s.autoClean == AutoCleanFrequency.OFF -> Summary(tr("выключена", "off"))
        !full -> waiting()
        else -> Summary(s.autoClean.label)
    }

    fun automation(s: Settings, full: Boolean, missedStart: Boolean): Summary {
        val all = listOf(s.keepRunning, s.autoBoost, s.scheduleMinutes > 0, s.lowMemoryAlert, s.autoClean != AutoCleanFrequency.OFF)
        val warn = listOf(background(s, missedStart), boost(s, full), clean(s, full)).any { it.tone == Tone.WARN }
        return Summary(tr("включено ${all.count { it }} из ${all.size}", "${all.count { it }} of ${all.size} on"), if (warn) Tone.WARN else Tone.PLAIN)
    }

    fun apps(n: Int) = Summary(if (n == 0) tr("пусто", "empty") else count(n, "приложение", "приложения", "приложений", "app", "apps"))

    private fun waiting() = Summary(tr("ждёт полный режим", "waits for full mode"), Tone.WARN)
}

val ThemeMode.label: String
    get() = when (this) {
        ThemeMode.SYSTEM -> tr("Как в системе", "System")
        ThemeMode.LIGHT -> tr("Светлая", "Light")
        ThemeMode.DARK -> tr("Тёмная", "Dark")
    }
