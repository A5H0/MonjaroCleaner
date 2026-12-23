package app.mcleaner.ui.cleanup

import app.mcleaner.core.i18n.tr
import app.mcleaner.core.junk.ProtectedCache
import app.mcleaner.domain.CacheCleaner
import app.mcleaner.domain.Kept
import app.mcleaner.domain.TrimResult

/** What «Очистить внутренний у всех» says when done. */
object TrimMessage {
    fun text(r: TrimResult): String {
        val entries = r.kept.keys.mapNotNull(ProtectedCache::of)
        if (r.backupFailed) {
            val what = ProtectedCache.ENTRIES.joinToString(", ") { tr(it.what, it.whatEn) }
            return tr(
                "Кэш не очищен: не удалось сохранить $what. Попробуйте ещё раз.",
                "Cache not cleared: could not save $what. Please try again.",
            )
        }
        val failed = entries.filter { r.kept[it.pkg] == Kept.RESTORE_FAILED }
        val restored = entries.filter { r.kept[it.pkg] == Kept.RESTORED }
        val notBack = failed.joinToString("; ") { tr("у ${it.whose} не удалось вернуть ${it.what}", "${it.whoseEn}: could not put back ${it.whatEn}") } +
            tr(" (копия — в ${CacheCleaner.KEEP_DIR})", " (the copy is in ${CacheCleaner.KEEP_DIR})")
        if (!r.trimmed) {
            return tr("Не удалось очистить кэш", "Could not clear cache") +
                if (failed.isEmpty()) "" else ". " + notBack.replaceFirstChar { it.uppercase() }
        }
        return tr("Кэш всех приложений очищен", "All apps' cache cleared") + when {
            failed.isNotEmpty() -> tr(", но ", ", but ") + notBack
            restored.isNotEmpty() -> ". " + restored.joinToString("; ") { tr(it.what, it.whatEn) }.replaceFirstChar { it.uppercase() } + tr(" сохранено", " kept")
            else -> ""
        }
    }
}
