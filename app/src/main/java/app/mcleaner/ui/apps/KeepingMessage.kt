package app.mcleaner.ui.apps

import app.mcleaner.core.i18n.tr
import app.mcleaner.core.junk.ProtectedCache
import app.mcleaner.domain.InternalCache
import app.mcleaner.domain.KeepingResult
import app.mcleaner.ui.common.Formatters

/**
 * What «Очистить кэш» says for an app in [ProtectedCache]. It never sends the user to the system's «Очистить
 * кэш»: that button would wipe the kept files too.
 */
object KeepingMessage {
    /** [available]: the full mode is on; without it nothing can be cleared file by file. */
    fun text(label: String, entry: ProtectedCache.Entry, r: KeepingResult?, available: Boolean): String {
        val what = tr(entry.what, entry.whatEn)
        val systemButton = tr(
            "системная кнопка «Очистить кэш» сбросит $what",
            "the system «Clear cache» button would reset $what",
        )
        if (r == null) {
            return if (available) tr("$label: кэш не очищен. Не очищайте его в системной карточке: ", "$label: cache not cleared. Do not clear it in the system app page: ") + systemButton
            else tr("$label: кэш этого приложения MCleaner чистит бережно только в полном режиме, а ", "$label: MCleaner clears this app's cache carefully only in full mode, and ") + systemButton
        }
        val size = if (r.freedBytes > 0) " (${Formatters.size(r.freedBytes)})" else ""
        val kept = if (r.kept > 0) tr(". Файлы, где хранится $what, оставлены", ". The files that keep $what were left") else ""
        return when (r.internal) {
            InternalCache.CLEARED -> tr("$label: кэш очищен", "$label: cache cleared") + size + kept
            InternalCache.PARTLY -> tr("$label: кэш очищен не полностью", "$label: cache partly cleared") + size + kept
            InternalCache.NO_ROOT -> tr("$label: внешний кэш очищен", "$label: external cache cleared") + size + kept +
                tr(". Внутренний на этой магнитоле не очистить, а ", ". The internal one cannot be cleared on this head unit, and ") + systemButton
        }
    }
}
