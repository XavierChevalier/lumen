package app.lumen.core.text

import java.text.Normalizer

object TextMatching {
    private val diacritics = Regex("\\p{Mn}+")
    private val nonAlnum = Regex("[^a-z0-9]+")

    /** Said around the name, absent from it: "la lumière du salon" is "Salon lumière". */
    private val articles = setOf("le", "la", "les", "l", "un", "une", "des", "du", "de", "d", "au", "aux")

    /** "Lumière du Salon!" → "lumiere du salon" */
    fun normalize(text: String): String =
        Normalizer.normalize(text.lowercase(), Normalizer.Form.NFD)
            .replace(diacritics, "")
            .replace(nonAlnum, " ")
            .trim()

    /**
     * Score in [0, 1]. 1 = exact normalized match; token containment scores high;
     * falls back to a normalized Levenshtein similarity for typos ("whatsap").
     */
    fun score(query: String, candidate: String): Double {
        val q = normalize(query)
        val c = normalize(candidate)
        if (q.isEmpty() || c.isEmpty()) return 0.0
        if (q == c) return 1.0
        if (c.startsWith(q)) return 0.95
        val cTokens = c.split(' ')
        val qTokens = q.split(' ').filterNot { it in articles }.ifEmpty { q.split(' ') }
        if (qTokens.all { qt -> cTokens.any { it.startsWith(qt) } }) return 0.85
        if (c.contains(q)) return 0.8
        val distance = levenshtein(q, c)
        return (1.0 - distance.toDouble() / maxOf(q.length, c.length)).coerceAtLeast(0.0) * 0.75
    }

    fun <T> best(query: String, items: List<T>, threshold: Double = 0.5, key: (T) -> List<String>): List<T> =
        items.map { item -> item to key(item).maxOf { score(query, it) } }
            .filter { it.second >= threshold }
            .sortedByDescending { it.second }
            .map { it.first }

    private fun levenshtein(a: String, b: String): Int {
        var prev = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val cur = IntArray(b.length + 1)
            cur[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                cur[j] = minOf(cur[j - 1] + 1, prev[j] + 1, prev[j - 1] + cost)
            }
            prev = cur
        }
        return prev[b.length]
    }
}
