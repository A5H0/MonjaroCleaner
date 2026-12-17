package app.mcleaner.core.i18n

import java.util.concurrent.ConcurrentHashMap

/**
 * Arabic text for [tr]: looked up by the English variant, so call sites keep `tr(ru, en)` unchanged.
 * The table is `i18n/ar.tsv` (English<TAB>Arabic). Strings built with templates are matched by patterns:
 * `"Free {0} · {1}%"` matches «Free 1.2 GB · 45%». Anything missing stays in English.
 */
internal object ArabicText {
    private class Pattern(
        val prefix: String,
        val suffix: String,
        val regex: Regex,
        /** Arabic literal parts; between them go the captured groups in [groups]. */
        val parts: List<String>,
        val groups: IntArray,
        val literalLength: Int,
    )

    private val exact = HashMap<String, String>()
    private val patterns = ArrayList<Pattern>()
    private val cache = ConcurrentHashMap<String, String>()

    @Volatile
    private var loaded = false

    fun get(en: String): String {
        if (en.isEmpty()) return en
        if (!loaded) load()
        exact[en]?.let { return it }
        cache[en]?.let { return it }
        val r = match(en, 0)
        if (cache.size > 3000) cache.clear()
        cache[en] = r
        return r
    }

    private fun match(en: String, depth: Int): String {
        exact[en]?.let { return it }
        if (depth > 3) return en
        for (p in patterns) {
            if (en.length < p.prefix.length + p.suffix.length || !en.startsWith(p.prefix) || !en.endsWith(p.suffix)) continue
            val m = p.regex.matchEntire(en) ?: continue
            return buildString {
                p.parts.forEachIndexed { i, part ->
                    append(part)
                    if (i < p.groups.size) {
                        val g = p.groups[i]
                        if (g in 1 until m.groupValues.size) append(match(m.groupValues[g], depth + 1))
                    }
                }
            }
        }
        return en
    }

    @Synchronized
    private fun load() {
        if (loaded) return
        val text = ArabicText::class.java.getResourceAsStream("/i18n/ar.tsv")?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty()
        for (line in text.lineSequence()) {
            if (line.isBlank() || line.startsWith("#")) continue
            val tab = line.indexOf('\t')
            if (tab <= 0) continue
            val key = unescape(line.substring(0, tab))
            val value = unescape(line.substring(tab + 1))
            if (PLACEHOLDER.containsMatchIn(key)) addPattern(key, value) else exact[key] = value
        }
        // The most specific pattern first: «Whitelist: {0} apps. Auto-boost: {1}…» before «Whitelist: {0}».
        patterns.sortByDescending { it.literalLength }
        loaded = true
    }

    private fun addPattern(key: String, value: String) {
        val (keyParts, keyIdx) = split(key)
        val (valueParts, valueIdx) = split(value)
        val literal = keyParts.sumOf { it.length }
        // Very short patterns («{0} s», «of {0}») take only numbers, never other text.
        val group = if (literal < 5) "([^A-Za-z\\u0600-\\u06FF]*?)" else "(.*?)"
        val re = buildString {
            keyParts.forEachIndexed { i, part ->
                if (part.isNotEmpty()) append(Regex.escape(part))
                if (i < keyIdx.size) append(group)
            }
        }
        val groups = IntArray(valueIdx.size) { keyIdx.indexOf(valueIdx[it]) + 1 }
        patterns += Pattern(keyParts.first(), keyParts.last(), Regex(re, RegexOption.DOT_MATCHES_ALL), valueParts, groups, literal)
    }

    /** "a{0}b{1}c" → (["a", "b", "c"], [0, 1]). */
    private fun split(s: String): Pair<List<String>, List<Int>> {
        val parts = ArrayList<String>()
        val idx = ArrayList<Int>()
        var last = 0
        for (m in PLACEHOLDER.findAll(s)) {
            parts += s.substring(last, m.range.first)
            idx += m.groupValues[1].toInt()
            last = m.range.last + 1
        }
        parts += s.substring(last)
        return parts to idx
    }

    private fun unescape(s: String): String {
        if ('\\' !in s) return s
        val b = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length) {
                when (s[i + 1]) {
                    'n' -> b.append('\n')
                    't' -> b.append('\t')
                    else -> b.append(s[i + 1])
                }
                i += 2
            } else {
                b.append(c); i++
            }
        }
        return b.toString()
    }

    private val PLACEHOLDER = Regex("\\{(\\d+)\\}")
}
