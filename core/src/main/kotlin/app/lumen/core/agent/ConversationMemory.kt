package app.lumen.core.agent

import app.lumen.core.llm.ChatMessage
import app.lumen.core.llm.ContentBlock
import app.lumen.core.llm.Role

/**
 * Keeps context between invocations ("et celle de la cuisine ?") but forgets after [ttlMillis]
 * of inactivity so a new summon starts fresh. Bounded to [maxMessages], always cut on a
 * plain user turn so tool_use/tool_result pairs are never split.
 */
class ConversationMemory(
    private val clock: () -> Long,
    private val ttlMillis: Long = 5 * 60_000,
    private val maxMessages: Int = 30,
) {
    private var messages: List<ChatMessage> = emptyList()
    private var lastTouched = 0L

    @Synchronized
    fun snapshot(): List<ChatMessage> {
        if (clock() - lastTouched > ttlMillis) messages = emptyList()
        return messages
    }

    @Synchronized
    fun replace(transcript: List<ChatMessage>) {
        messages = trim(transcript)
        lastTouched = clock()
    }

    @Synchronized
    fun clear() {
        messages = emptyList()
    }

    private fun trim(all: List<ChatMessage>): List<ChatMessage> {
        if (all.size <= maxMessages) return all
        fun opensTurn(i: Int) = all[i].role == Role.USER && all[i].content.none { it is ContentBlock.ToolResult }
        // An exchange with many tool calls can be longer than the bound on its own: keep it whole.
        val start = (all.size - maxMessages until all.size).firstOrNull(::opensTurn)
            ?: all.indices.lastOrNull(::opensTurn)
            ?: return emptyList()
        return all.subList(start, all.size)
    }
}
