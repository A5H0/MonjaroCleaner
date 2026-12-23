package app.mcleaner.ui.common

import app.mcleaner.core.i18n.Lang
import app.mcleaner.core.i18n.Language
import app.mcleaner.core.i18n.tr
import java.util.Locale
import kotlin.math.roundToLong

object Formatters {
    private const val MB = 1024.0 * 1024
    private const val GB = 1024.0 * MB
    private val ru = Locale.forLanguageTag("ru-RU")
    private val numLocale: Locale get() = if (Lang.current == Language.RU) ru else Locale.US

    fun bytes(b: Long): String {
        val v = b.coerceAtLeast(0)
        return if (v >= GB) "${gigs(v)} ${tr("ГБ", "GB")}" else "${(v / MB).roundToLong()} ${tr("МБ", "MB")}"
    }

    fun kb(kb: Long): String = bytes(kb * 1024)

    /** Like [bytes], but small files in KB (rounded up) instead of «0 МБ». */
    fun size(b: Long): String {
        val v = b.coerceAtLeast(0)
        return if (v >= 1024 * 1024) bytes(v) else "${(v + 1023) / 1024} ${tr("КБ", "KB")}"
    }

    /** CPU load: «0%», «2,5%», «12%». */
    fun percent(p: Double): String = when {
        p <= 0.0 -> "0%"
        p < 10 -> String.format(java.util.Locale.ROOT, "%.1f", p).replace(".", tr(",", ".")).removeSuffix(tr(",0", ".0")) + "%"
        else -> "${p.toInt()}%"
    }

    /** [part] of [whole] in percent: «12%», «0,4%», «<0,1%»; never over 100%. */
    fun share(part: Long, whole: Long): String {
        if (whole <= 0 || part <= 0) return "0%"
        val p = (part * 100.0 / whole).coerceAtMost(100.0)
        return if (p < 0.1) tr("<0,1%", "<0.1%") else percent(p)
    }

    fun usedOfTotal(usedBytes: Long, totalBytes: Long): String =
        "${gigs(usedBytes.coerceAtLeast(0))} / ${gigs(totalBytes.coerceAtLeast(0))} ${tr("ГБ", "GB")}"

    /** Every date on screen: «07/12/26 14:46» (day/month/year, 24-hour), whatever the system locale. */
    fun dateTime(ms: Long, zone: java.util.TimeZone = java.util.TimeZone.getDefault()): String =
        java.text.SimpleDateFormat("dd/MM/yy HH:mm", Locale.ROOT).apply { timeZone = zone }.format(java.util.Date(ms))

    /** A stamp the system prints as «2026-11-25 15:54:19» → «25/11/26 15:54»; any other text is kept as is. */
    fun systemDate(text: String): String {
        val m = Regex("""^(\d{2})(\d{2})-(\d{2})-(\d{2}) (\d{2}:\d{2})(:\d{2})?$""").find(text.trim()) ?: return text
        val (_, yy, mm, dd, hm) = m.destructured
        return "$dd/$mm/$yy $hm"
    }

    private fun gigs(b: Long): String = String.format(numLocale, "%.1f", b / GB).removeSuffix(",0").removeSuffix(".0")
}
