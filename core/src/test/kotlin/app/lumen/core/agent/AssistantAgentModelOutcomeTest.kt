package app.lumen.core.agent

import app.lumen.core.llm.ChatMessage
import app.lumen.core.llm.ContentBlock
import app.lumen.core.llm.LlmResponse
import app.lumen.core.llm.Role
import app.lumen.core.llm.StopReason
import app.lumen.core.testing.RecordingTool
import app.lumen.core.testing.ScriptedLlm
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** What the agent does with the ways a model call can end other than a plain answer or a clean tool call. */
class AssistantAgentModelOutcomeTest {
    private val events = mutableListOf<AgentEvent>()
    private val heard: String
        get() = events.filterIsInstance<AgentEvent.TextDelta>().joinToString("") { it.text }

    private fun agent(llm: ScriptedLlm, vararg tools: AssistantTool, systemPrompt: () -> String = { "system" }) =
        AssistantAgent(llm, { ToolRegistry(tools.toList()) }, { true }, systemPrompt)

    private val thinking = ContentBlock.Thinking(JsonObject(mapOf("type" to JsonPrimitive("thinking"))))

    private fun toolCall(invalidInput: String? = null) =
        ContentBlock.ToolUse("c1", "send_message", JsonObject(emptyMap()), invalidInput)

    @Test
    fun `a tool call cut off by the token limit is not run and the conversation stays usable`() = runTest {
        val tool = RecordingTool("send_message")
        val llm = ScriptedLlm(LlmResponse(listOf(toolCall()), StopReason.MAX_TOKENS))

        val result = agent(llm, tool).run(listOf(ChatMessage.user("écris à Marie")), events::add)

        assertTrue(tool.calls.isEmpty())
        assertTrue(result.finalText.startsWith("Ma réponse a été coupée"))
        assertEquals(result.finalText, heard)
        // A tool call without its result would get every later request of the conversation rejected.
        assertTrue(result.transcript.none { message -> message.content.any { it is ContentBlock.ToolUse } })
        assertEquals(ChatMessage.assistant(result.finalText), result.transcript.last())
    }

    @Test
    fun `an answer cut off by the token limit says so after the text already given`() = runTest {
        val llm = ScriptedLlm(LlmResponse(listOf(ContentBlock.Text("Il était une fois")), StopReason.MAX_TOKENS))

        val result = agent(llm).run(listOf(ChatMessage.user("raconte")), events::add)

        assertTrue(result.finalText.startsWith("Il était une fois Ma réponse a été coupée"))
        assertEquals(result.finalText, heard)
    }

    @Test
    fun `a tool call with unreadable input goes back to the model as an error without being run`() = runTest {
        val tool = RecordingTool("send_message")
        val llm = ScriptedLlm(
            LlmResponse(listOf(toolCall(invalidInput = """{"text": "j'arr""")), StopReason.TOOL_USE),
            ScriptedLlm.text("Je réessaie."),
        )

        agent(llm, tool).run(listOf(ChatMessage.user("écris à Marie")), events::add)

        assertTrue(tool.calls.isEmpty())
        val result = assertIs<ContentBlock.ToolResult>(llm.requests[1].messages.last().content.single())
        assertTrue(result.isError)
        assertEquals("""{"INVALID_JSON":"{\"text\": \"j'arr"}""", result.content)
    }

    @Test
    fun `a refusal is said to the user, runs nothing and is left out of the conversation`() = runTest {
        val tool = RecordingTool("send_message")
        val llm = ScriptedLlm(LlmResponse(listOf(toolCall()), StopReason.REFUSAL))
        val before = listOf(ChatMessage.user("salut"), ChatMessage.assistant("Bonjour."))

        val result = agent(llm, tool).run(before + ChatMessage.user("fais un truc interdit"), events::add)

        assertTrue(tool.calls.isEmpty())
        assertEquals("Je ne peux pas répondre à cette demande.", result.finalText)
        assertEquals(result.finalText, heard)
        assertEquals(before, result.transcript)
    }

    @Test
    fun `an answer with no text becomes a sentence instead of silence`() = runTest {
        val llm = ScriptedLlm(LlmResponse(listOf(thinking), StopReason.END_TURN))

        val result = agent(llm).run(listOf(ChatMessage.user("météo ?")), events::add)

        assertEquals("Je n'ai pas obtenu de réponse. Réessaie.", result.finalText)
        assertEquals(result.finalText, heard)
        assertEquals(ChatMessage.assistant(result.finalText), result.transcript.last())
    }

    @Test
    fun `every step of a turn sends the same system prompt`() = runTest {
        var minute = 0
        val llm = ScriptedLlm(ScriptedLlm.toolCall("c1", "home_assist"), ScriptedLlm.text("C'est fait."))

        agent(llm, RecordingTool("home_assist"), systemPrompt = { "Now: 21:0${minute++}" })
            .run(listOf(ChatMessage.user("éteins le salon")), events::add)

        assertEquals(listOf("Now: 21:00", "Now: 21:00"), llm.requests.map { it.system })
    }

    @Test
    fun `the model's reasoning goes back with its tool call and the result`() = runTest {
        val llm = ScriptedLlm(
            LlmResponse(listOf(thinking, toolCall()), StopReason.TOOL_USE),
            ScriptedLlm.text("Envoyé."),
        )

        agent(llm, RecordingTool("send_message")).run(listOf(ChatMessage.user("écris à Marie")), events::add)

        val (assistant, results) = llm.requests[1].messages.takeLast(2)
        assertEquals(Role.ASSISTANT, assistant.role)
        assertEquals(listOf(thinking, toolCall()), assistant.content)
        assertIs<ContentBlock.ToolResult>(results.content.single())
    }
}
