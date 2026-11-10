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
            val sentence = buffer.substring(0, end).trim()
            buffer.delete(0, end)
            if (sentence.isNotEmpty()) out += sentence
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
            if (c == '.' && next.isDigit()) continue
            if (next.isWhitespace()) return i + 1
        }
        return null
    }
}

object SpeechText {
    private val rules = listOf(
        Regex("```[\\s\\S]*?```") to " ",
        Regex("`([^`]*)`") to "$1",
        Regex("!?\\[([^\\]]*)]\\([^)]*\\)") to "$1",
        Regex("https?://\\S+") to "",
        Regex("(\\*\\*|\\*|~~)(\\S[^*~]*?)\\1") to "$2",
        Regex("^\\s{0,3}#{1,6}\\s*", RegexOption.MULTILINE) to "",
        Regex("^\\s*[-*+•]\\s+", RegexOption.MULTILINE) to "",
        Regex("[\\p{So}\\p{Cn}\\uFE0F\\u200D&&[^°]]") to "",
        Regex("[ \\t]{2,}") to " ",
    )

    /** Strips markdown/URLs/emoji so TTS doesn't read "astérisque". */
    fun sanitize(text: String): String = rules.fold(text) { acc, (re, rep) -> acc.replace(re, rep) }.trim()
}
