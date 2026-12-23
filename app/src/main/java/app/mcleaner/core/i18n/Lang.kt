package app.mcleaner.core.i18n

/** App language. Until one is chosen in «Настройки» it follows the system language: Russian, Arabic, else English. */
enum class Language { RU, EN, AR }

object Lang {
    /** The language for a system language code (`ru`, `ar`, `en`…); anything else gets English. */
    fun forSystem(code: String?): Language = when (code?.lowercase()) {
        "ru" -> Language.RU
        "ar" -> Language.AR
        else -> Language.EN
    }

    /** Set at app start from the saved choice; the activity is recreated when it changes. */
    @Volatile
    var current: Language = Language.RU
}

/**
 * The user-visible text in the current language. Keep both variants side by side at the call site.
 * Arabic is looked up by the English text in `i18n/ar.tsv` ([ArabicText]); a missing line stays in English.
 */
fun tr(ru: String, en: String): String = when (Lang.current) {
    Language.RU -> ru
    Language.EN -> en
    Language.AR -> ArabicText.get(en)
}

/** Russian noun form for [n]: 1 ускорение, 2 ускорения, 5 ускорений (11–14 → many). */
fun ruPlural(n: Long, one: String, few: String, many: String): String {
    val n100 = kotlin.math.abs(n) % 100
    val n10 = n100 % 10
    return when {
        n100 in 11..14 -> many
        n10 == 1L -> one
        n10 in 2..4 -> few
        else -> many
    }
}

/** "5 ускорений" / "5 boosts". */
fun count(n: Int, ruOne: String, ruFew: String, ruMany: String, enOne: String, enMany: String): String =
    "$n " + tr(ruPlural(n.toLong(), ruOne, ruFew, ruMany), if (n == 1) enOne else enMany)
