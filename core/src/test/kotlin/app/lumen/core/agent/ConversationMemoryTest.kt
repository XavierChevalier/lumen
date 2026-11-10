package app.lumen.core.agent

import app.lumen.core.llm.ChatMessage
import app.lumen.core.llm.ContentBlock
import app.lumen.core.llm.Role
import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.Test
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ConversationMemoryTest {
    private var now = 1_000_000L
    private val memory = ConversationMemory(clock = { now }, ttlMillis = 1_000, maxMessages = 4)

    @Test
    fun `keeps context within ttl and forgets after`() {
        memory.replace(listOf(ChatMessage.user("a"), ChatMessage.assistant("b")))
        now += 999
        assertEquals(2, memory.snapshot().size)
        now += 2
        assertTrue(memory.snapshot().isEmpty())
    }

    @Test
    fun `trimming never starts on a tool result`() {
        val toolUse = ChatMessage(Role.ASSISTANT, listOf(ContentBlock.ToolUse("1", "t", JsonObject(emptyMap()))))
        val toolResult = ChatMessage(Role.USER, listOf(ContentBlock.ToolResult("1", "ok")))
        memory.replace(
            listOf(
                ChatMessage.user("q1"), toolUse, toolResult, ChatMessage.assistant("a1"),
                ChatMessage.user("q2"), ChatMessage.assistant("a2"),
            ),
        )
        val kept = memory.snapshot()
        assertEquals("q2", kept.first().text)
        assertEquals(Role.USER, kept.first().role)
    }

    @Test
    fun `system prompt adapts to voice and lock state`() {
        val prompt = SystemPrompt.build(
            PromptContext(
                now = ZonedDateTime.of(2026, 11, 10, 7, 0, 0, 0, ZoneId.of("Europe/Paris")),
                locale = Locale.FRANCE,
                deviceLocked = true,
                voiceReplies = true,
            ),
        )
        assertTrue(prompt.contains("mardi 10 novembre 2026"))
        assertTrue(prompt.contains("No markdown"))
        assertTrue(prompt.contains("locked"))
    }
}
