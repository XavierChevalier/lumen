package app.lumen.core.agent

import app.lumen.core.llm.ChatMessage
import app.lumen.core.llm.ContentBlock
import app.lumen.core.llm.Role
import app.lumen.core.testing.RecordingTool
import app.lumen.core.testing.ScriptedLlm
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class AssistantAgentTest {
    private fun agent(
        llm: ScriptedLlm,
        vararg tools: AssistantTool,
        gate: ConfirmationGate = ConfirmationGate { true },
        maxSteps: Int = 8,
    ) = AssistantAgent(llm, { ToolRegistry(tools.toList()) }, gate, { "system" }, maxSteps)

    @Test
    fun `plain answer ends the loop after one call`() = runTest {
        val llm = ScriptedLlm(ScriptedLlm.text("Il fait beau."))
        val result = agent(llm).run(listOf(ChatMessage.user("météo ?"))) {}

        assertEquals("Il fait beau.", result.finalText)
        assertEquals(1, llm.requests.size)
        assertEquals(Role.ASSISTANT, result.transcript.last().role)
    }

    @Test
    fun `executes tool then feeds result back to the model`() = runTest {
        val tool = RecordingTool("home_assist")
        val llm = ScriptedLlm(
            ScriptedLlm.toolCall("c1", "home_assist", "text" to "éteins le salon"),
            ScriptedLlm.text("C'est fait."),
        )
        val events = mutableListOf<AgentEvent>()
        val result = agent(llm, tool).run(listOf(ChatMessage.user("éteins le salon")), events::add)

        assertEquals("éteins le salon", tool.calls.single()["text"]!!.jsonPrimitive.content)
        val toolResult = llm.requests[1].messages.last().content.single()
        assertIs<ContentBlock.ToolResult>(toolResult)
        assertEquals("c1", toolResult.toolUseId)
        assertEquals("done", toolResult.content)
        assertEquals("C'est fait.", result.finalText)
        assertTrue(events.any { it is AgentEvent.ToolStarted && it.label == "label:home_assist" })
        assertTrue(events.any { it is AgentEvent.ToolFinished && !it.output.isError })
        assertTrue(events.contains(AgentEvent.StepCompleted))
    }

    @Test
    fun `sensitive tool is not executed when user declines`() = runTest {
        val tool = RecordingTool("send_message", Sensitivity.CONFIRM)
        val asked = mutableListOf<ConfirmationRequest>()
        val llm = ScriptedLlm(ScriptedLlm.toolCall("c1", "send_message"), ScriptedLlm.text("Annulé."))

        agent(llm, tool, gate = { asked += it; false }).run(listOf(ChatMessage.user("x"))) {}

        assertTrue(tool.calls.isEmpty())
        assertEquals("label:send_message", asked.single().summary)
        val result = llm.requests[1].messages.last().content.single() as ContentBlock.ToolResult
        assertTrue(result.isError)
    }

    @Test
    fun `sensitive tool runs when confirmed`() = runTest {
        val tool = RecordingTool("send_message", Sensitivity.CONFIRM)
        val llm = ScriptedLlm(ScriptedLlm.toolCall("c1", "send_message"), ScriptedLlm.text("Envoyé."))
        agent(llm, tool, gate = { true }).run(listOf(ChatMessage.user("x"))) {}
        assertEquals(1, tool.calls.size)
    }

    @Test
    fun `tool exceptions become error results instead of crashing`() = runTest {
        val tool = RecordingTool("boom") { error("network down") }
        val llm = ScriptedLlm(ScriptedLlm.toolCall("c1", "boom"), ScriptedLlm.text("Échec."))
        agent(llm, tool).run(listOf(ChatMessage.user("x"))) {}

        val result = llm.requests[1].messages.last().content.single() as ContentBlock.ToolResult
        assertTrue(result.isError)
        assertTrue(result.content.contains("network down"))
    }

    @Test
    fun `unknown tool name yields an error result`() = runTest {
        val llm = ScriptedLlm(ScriptedLlm.toolCall("c1", "nope"), ScriptedLlm.text("ok"))
        agent(llm).run(listOf(ChatMessage.user("x"))) {}
        val result = llm.requests[1].messages.last().content.single() as ContentBlock.ToolResult
        assertTrue(result.isError)
    }

    @Test
    fun `stops after max steps`() = runTest {
        val tool = RecordingTool("loop")
        val llm = ScriptedLlm(*Array(3) { ScriptedLlm.toolCall("c$it", "loop") })
        val result = agent(llm, tool, maxSteps = 3).run(listOf(ChatMessage.user("x"))) {}
        assertEquals(3, tool.calls.size)
        assertTrue(result.finalText.contains("3 étapes"))
    }

    @Test
    fun `policy gate auto-confirms without asking`() = runTest {
        var asked = false
        val gate = PolicyConfirmationGate({ true }) { asked = true; false }
        assertTrue(gate.confirm(ConfirmationRequest("t", "s")))
        assertEquals(false, asked)
    }
}
