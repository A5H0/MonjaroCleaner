package app.mcleaner.ui.icons

import app.mcleaner.core.i18n.tr
import app.mcleaner.core.launcher.CheckState
import app.mcleaner.core.launcher.IconSort
import app.mcleaner.domain.ApplyResult
import app.mcleaner.domain.BaseCleanup
import app.mcleaner.domain.CopyResult
import app.mcleaner.domain.WatchState

/** The texts of «Иконки лаунчера», kept apart so they can be checked without a device. */
object IconTexts {
    fun sort(s: IconSort): String = when (s) {
        IconSort.MOST_USED -> tr("Частые первыми", "Most used first")
        IconSort.PACK -> tr("Убрать пустые места", "Close the gaps")
        IconSort.ALPHABET -> tr("По алфавиту", "Alphabetical")
        IconSort.CAR_FIRST -> tr("Сначала приложения машины", "Car's apps first")
        IconSort.YOURS_FIRST -> tr("Сначала ваши приложения", "Your apps first")
        IconSort.NEWEST -> tr("Сначала новые", "Newest first")
    }

    fun sortHint(s: IconSort): String = when (s) {
        IconSort.MOST_USED -> tr("по запускам за 30 дней", "by launches over 30 days")
        IconSort.PACK -> tr("порядок остаётся прежним", "the order stays the same")
        IconSort.ALPHABET -> tr("по названию", "by name")
        IconSort.CAR_FIRST -> tr("затем ваши, в каждой группе частые первыми", "then yours, most used first in each group")
        IconSort.YOURS_FIRST -> tr("затем приложения машины, в каждой группе частые первыми", "then the car's, most used first in each group")
        IconSort.NEWEST -> tr("по дате установки", "by install date")
    }

    fun sorted(s: IconSort): String =
        tr("Расставлено: ${sort(s)}. Можно поправить руками, затем «Применить».", "Sorted: ${sort(s)}. Adjust by hand, then «Apply».")

    fun rolledBack(s: WatchState.RolledBack): String {
        val why = when (s.why) {
            CheckState.CRASHED -> tr("окно приложений лаунчера упало после запуска", "the launcher's all-apps window crashed after starting")
            else -> tr(
                "окно приложений показало другой порядок" + if (s.wrong.isEmpty()) "" else " (${s.wrong.take(3).joinToString(", ")})",
                "the all-apps window showed another order" + if (s.wrong.isEmpty()) "" else " (${s.wrong.take(3).joinToString(", ")})",
            )
        }
        return if (s.restored) tr("Иконки: $why — прежняя раскладка возвращена.", "Icons: $why — the previous layout is back.")
        else if (s.failed == "bounds") tr(
            "Иконки: $why. Прежняя раскладка не возвращена: в ней иконка стоит за краем страницы, и лаунчер на этом падает.",
            "Icons: $why. The previous layout was not put back: an icon in it is outside its page, which crashes the launcher.",
        )
        else tr(
            "Иконки: $why, а прежнюю раскладку вернуть не удалось. Копия лежит в /data/local/tmp/mcleaner-launcher/before-apply.",
            "Icons: $why, and the previous layout could not be put back. The copy is in /data/local/tmp/mcleaner-launcher/before-apply.",
        )
    }

    fun applied(r: ApplyResult): String = when (r) {
        is ApplyResult.Applied -> tr("Записано. ", "Written. ") + when (r.base) {
            BaseCleanup.REMOVED -> tr("Из базы лаунчера убрано старых копий раскладки: ${r.removedRows} строк. ", "Old copies of the layout removed from the launcher's base: ${r.removedRows} rows. ")
            BaseCleanup.FAILED -> tr("Старые копии из базы убрать не вышло. ", "Old copies could not be removed from the base. ")
            BaseCleanup.SKIPPED, BaseCleanup.NO_BASE -> ""
        } + tr("Откройте окно приложений («4 квадратика»).", "Open the all-apps window («4 squares»).")
        is ApplyResult.NotStarted -> tr("Ничего не изменено: ", "Nothing changed: ") + when (r.why) {
            "save" -> tr("не удалось сохранить раскладку перед записью.", "the layout could not be saved first.")
            "stop" -> tr("окно приложений не закрылось.", "the all-apps window did not close.")
            "changed" -> tr("лаунчер успел поменять свои файлы — откройте редактор заново.", "the launcher changed its files meanwhile — reopen the editor.")
            else -> tr("не удалось прочитать раскладку.", "the layout could not be read.")
        }
        is ApplyResult.RolledBack ->
            if (r.restored) tr("Записать не удалось, прежняя раскладка возвращена.", "Writing failed; the previous layout is back.")
            else tr("Записать не удалось, и прежнюю раскладку вернуть тоже. Копия: /data/local/tmp/mcleaner-launcher/before-apply.", "Writing failed and the previous layout could not be put back. Copy: /data/local/tmp/mcleaner-launcher/before-apply.")
    }

    fun saved(r: CopyResult): String =
        if (r.ok) tr("Раскладка сохранена: ${r.files} иконок и база лаунчера.", "Layout saved: ${r.files} icons and the launcher's base.")
        else tr("Сохранить не удалось (${r.why}).", "Could not save (${r.why}).")

    fun restored(r: CopyResult): String =
        if (r.ok) tr("Раскладка возвращена. Откройте окно приложений, чтобы увидеть её.", "Layout put back. Open the all-apps window to see it.")
        else if (r.why == "bounds") tr("Раскладка не возвращена: в ней иконка стоит за краем страницы, и лаунчер на этом падает.", "Not put back: an icon in this layout is outside its page, which crashes the launcher.")
        else if (r.why == "nocopy") tr("Сохранённой раскладки нет.", "There is no saved layout.")
        else tr("Вернуть не удалось (${r.why}).", "Could not put it back (${r.why}).")

    fun oldCopies(n: Int): String = tr(
        "В базе лаунчера $n лишних строк: старые копии раскладки, которые прошивка дописывает при каждом открытии окна и не удаляет, отчего оно открывается медленно. «Применить» их уберёт.",
        "The launcher's base has $n extra rows: old copies of the layout the firmware adds at every opening of the window and never removes, which slows it down. «Apply» removes them.",
    )

    fun hidden(titles: Collection<String>): String = tr(
        "Лаунчер не показывает: ${titles.joinToString(", ")}. Места они не занимают.",
        "The launcher does not show: ${titles.joinToString(", ")}. They take no place.",
    )

    fun shared(titles: Collection<String>): String = tr(
        "Одно имя у двух приложений: ${titles.joinToString(", ")}. Лаунчер помнит для них одно место, поэтому вторая иконка встанет сама.",
        "Two apps share a name: ${titles.joinToString(", ")}. The launcher keeps one place for them, so the second icon lands elsewhere.",
    )

    fun leftovers(titles: Collection<String>): String = tr(
        "Файлы удалённых приложений: ${titles.joinToString(", ")}. «Применить» их уберёт.",
        "Files of removed apps: ${titles.joinToString(", ")}. «Apply» removes them.",
    )
}
