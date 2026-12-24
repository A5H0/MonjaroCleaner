package app.mcleaner.ui.icons

import app.mcleaner.core.i18n.tr
import app.mcleaner.core.launcher.CheckState
import app.mcleaner.domain.ApplyResult
import app.mcleaner.domain.BaseCleanup
import app.mcleaner.domain.CopyResult
import app.mcleaner.domain.WatchState

/** The texts of «Иконки лаунчера», kept apart so they can be checked without a device. */
object IconTexts {
    fun rolledBack(s: WatchState.RolledBack): String {
        val why = when (s.why) {
            CheckState.CRASHED -> tr("окно приложений лаунчера упало после запуска", "the launcher's all-apps window crashed after starting")
            else -> tr(
                "окно приложений показало другой порядок" + if (s.wrong.isEmpty()) "" else " (${s.wrong.take(3).joinToString(", ")})",
                "the all-apps window showed another order" + if (s.wrong.isEmpty()) "" else " (${s.wrong.take(3).joinToString(", ")})",
            )
        }
        return if (s.restored) tr("Иконки: $why — прежняя раскладка возвращена.", "Icons: $why — the previous layout is back.")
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
        else if (r.why == "nocopy") tr("Сохранённой раскладки нет.", "There is no saved layout.")
        else tr("Вернуть не удалось (${r.why}).", "Could not put it back (${r.why}).")

    fun oldCopies(n: Int): String = tr(
        "В базе лаунчера $n лишних строк: старые копии раскладки, которые прошивка дописывает при каждом открытии окна и не удаляет, отчего оно открывается медленно. «Применить» их уберёт.",
        "The launcher's base has $n extra rows: old copies of the layout the firmware adds at every opening of the window and never removes, which slows it down. «Apply» removes them.",
    )

    fun leftovers(titles: Collection<String>): String = tr(
        "Файлы удалённых приложений: ${titles.joinToString(", ")}. «Применить» их уберёт.",
        "Files of removed apps: ${titles.joinToString(", ")}. «Apply» removes them.",
    )
}
