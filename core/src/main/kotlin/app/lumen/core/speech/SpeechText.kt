package app.lumen.core.speech

/**
 * Splits a streamed answer into speakable sentences as soon as they complete, so TTS starts
 * after the first sentence instead of after the whole answer (perceived latency ÷ 3).
 */
class SentenceChunker(private val minLength: Int = 12) {
    private val buffer = StringBuilder()

    /** Returns complete sentences found after appending [delta]. */
    fun push(delta: String): List<String> {
        buffer.append(delta)
        val out = mutableListOf<String>()
        while (true) {
            val end = findBoundary() ?: break
            out += buffer.substring(0, end).trim()
            buffer.delete(0, end)
        }
        return out
    }

    /** Remaining text at end of stream. */
    fun flush(): String? = buffer.toString().trim().also { buffer.clear() }.ifEmpty { null }

    fun reset() = buffer.clear()

    private fun findBoundary(): Int? {
        for (i in buffer.indices) {
            val c = buffer[i]
            if (c == '\n' && buffer.substring(0, i).isNotBlank()) return i + 1
            val isTerminal = c == '.' || c == '!' || c == '?' || c == '…'
            if (!isTerminal || i + 1 < minLength) continue
            if (i + 1 >= buffer.length) return null // wait: could be "3." of "3.5" or "..."
            val next = buffer[i + 1]
            if (c == '.' && (next.isDigit() || endsWithAbbreviation(i))) continue
            if (next.isWhitespace()) return i + 1
        }
        return null
    }

    /** "M. Dupont", "J. K. Rowling", "etc. au retour": the dot at [dot] does not end the sentence. */
    private fun endsWithAbbreviation(dot: Int): Boolean {
        var start = dot
        while (start > 0 && buffer[start - 1].isLetter()) start--
        val word = buffer.substring(start, dot)
        return word.length == 1 || word.lowercase() in abbreviations
    }

    private companion object {
        val abbreviations = setOf(
            "mm", "mme", "mlle", "mr", "mrs", "ms", "dr", "pr", "st", "ste", "av", "bd", "cf", "ex", "env", "etc",
            "tél", "vs",
        )
    }
}

object SpeechText {
    private val rules = listOf(
        Regex("```[\\s\\S]*?```") to " ",
        Regex("`([^`]*)`") to "$1",
        Regex("!?\\[([^\\]]*)]\\([^)]*\\)") to "$1",
        Regex("https?://\\S+") to "",
        Regex("\\s*\\[\\d+]") to "",
        Regex("(\\*{1,3}|~~|__)(\\S[^*~]*?)\\1") to "$2",
        Regex("^\\s{0,3}#{1,6}\\s*", RegexOption.MULTILINE) to "",
        Regex("^\\s*[-*+•]\\s+", RegexOption.MULTILINE) to "",
        Regex("[ \\t]*[\\p{So}\\p{Cn}\\uFE0F\\u200D\\x{1F3FB}-\\x{1F3FF}&&[^°]]+") to "",
        Regex("[ \\t]{2,}") to " ",
    )

    /** Strips markdown/URLs/emoji so TTS doesn't read "astérisque". */
    fun sanitize(text: String): String = rules.fold(text) { acc, (re, rep) -> acc.replace(re, rep) }.trim()
}
