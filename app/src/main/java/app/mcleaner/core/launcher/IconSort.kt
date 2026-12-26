package app.mcleaner.core.launcher

import java.text.Collator
import java.util.Locale

/** The ready orders of «Упорядочить». */
enum class IconSort(val byUsage: Boolean) {
    MOST_USED(true),

    /** The order stays, the empty cells go. */
    PACK(false),
    ALPHABET(false),
    CAR_FIRST(true),
    YOURS_FIRST(true),
    NEWEST(false),
}

/** What the orders look at: the icon's name, whether its app came with the firmware (null: unknown) and when it was installed. */
data class SortFacts(val label: String, val system: Boolean?, val installedAt: Long)

object IconSorter {
    /** [keys] in their present order; equal ones keep it. [score]: openings, empty without usage access. */
    fun order(sort: IconSort, keys: List<String>, facts: Map<String, SortFacts>, score: Map<String, Double>): List<String> {
        fun usage(k: String) = -(score[k] ?: 0.0)
        // An icon whose app is not known goes after both kinds.
        fun kind(k: String, systemFirst: Boolean) = when (facts[k]?.system) {
            null -> 2
            systemFirst -> 0
            else -> 1
        }
        return when (sort) {
            IconSort.MOST_USED -> keys.sortedBy(::usage)
            IconSort.PACK -> keys
            IconSort.ALPHABET -> {
                // Latin, then Cyrillic, then Arabic, whatever the app's language is.
                val collator = Collator.getInstance(Locale.ENGLISH).apply { strength = Collator.SECONDARY }
                keys.sortedWith { a, b -> collator.compare(facts[a]?.label ?: a, facts[b]?.label ?: b) }
            }
            IconSort.CAR_FIRST, IconSort.YOURS_FIRST -> {
                val systemFirst = sort == IconSort.CAR_FIRST
                keys.sortedWith(compareBy({ kind(it, systemFirst) }, { usage(it) }))
            }
            IconSort.NEWEST -> keys.sortedByDescending { facts[it]?.installedAt ?: 0L }
        }
    }
}
