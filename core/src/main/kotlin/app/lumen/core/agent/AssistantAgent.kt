package app.lumen.core.agent

import app.lumen.core.json.ToolInputException
import app.lumen.core.llm.ChatMessage
import app.lumen.core.llm.ContentBlock
import app.lumen.core.llm.LlmClient
import app.lumen.core.llm.LlmRequest
import app.lumen.core.llm.Role
import app.lumen.core.llm.StopReason
import kotlinx.coroutines.CancellationException

sealed interface AgentEvent {
    data class TextDelta(val text: String) : AgentEvent

    data class ToolStarted(val callId: String, val toolName: String, val label: String) : AgentEvent

    data class ToolFinished(val callId: String, val output: ToolOutput) : AgentEvent

    /** Emitted between two model calls: text already streamed belongs to a finished step. */
    data object StepCompleted : AgentEvent
}

data class AgentResult(val transcript: List<ChatMessage>, val finalText: String)

/**
 * The tool-use loop: model → tools → model … until the model answers in plain text.
 * Single responsibility: orchestration. Knows nothing about Android, HTTP or speech.
 */
class AssistantAgent(
    private val llm: LlmClient,
    private val tools: () -> ToolRegistry,
    private val confirmation: ConfirmationGate,
    private val systemPrompt: () -> String,
    private val maxSteps: Int = 8,
) {
    suspend fun run(history: List<ChatMessage>, onEvent: suspend (AgentEvent) -> Unit): AgentResult {
        val registry = tools()
        val transcript = history.toMutableList()
        val spoken = StringBuilder()

        repeat(maxSteps) { step ->
            if (step > 0) onEvent(AgentEvent.StepCompleted)
            val response = llm.complete(
                LlmRequest(system = systemPrompt(), messages = transcript, tools = registry.specs),
            ) { delta ->
                spoken.append(delta)
                onEvent(AgentEvent.TextDelta(delta))
            }
            if (response.content.isNotEmpty()) transcript += ChatMessage(Role.ASSISTANT, response.content)

            val calls = response.toolUses
            if (response.stopReason != StopReason.TOOL_USE || calls.isEmpty()) {
                return AgentResult(transcript, response.text.ifBlank { spoken.toString() })
            }
            spoken.clear()
            val results = calls.map { call -> execute(registry, call, onEvent) }
            transcript += ChatMessage(Role.USER, results)
        }
        val fallback = "Je me suis arrêté après $maxSteps étapes sans terminer."
        transcript += ChatMessage.assistant(fallback)
        return AgentResult(transcript, fallback)
    }

    private suspend fun execute(
        registry: ToolRegistry,
        call: ContentBlock.ToolUse,
        onEvent: suspend (AgentEvent) -> Unit,
    ): ContentBlock.ToolResult {
        val tool = registry.find(call.name)
            ?: return ContentBlock.ToolResult(call.id, "Unknown tool '${call.name}'", isError = true)
        val label = runCatching { tool.describe(call.input) }.getOrDefault(call.name)
        onEvent(AgentEvent.ToolStarted(call.id, call.name, label))

        val output = try {
            if (tool.sensitivity(call.input) == Sensitivity.CONFIRM &&
                !confirmation.confirm(ConfirmationRequest(call.name, label))
            ) {
                ToolOutput.error("The user declined this action. Do not retry it; acknowledge briefly.")
            } else {
                tool.execute(call.input)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: ToolInputException) {
            ToolOutput.error("Invalid input: ${e.message}")
        } catch (e: Exception) {
            ToolOutput.error("${e::class.simpleName}: ${e.message}")
        }
        onEvent(AgentEvent.ToolFinished(call.id, output))
        return ContentBlock.ToolResult(call.id, output.content.ifBlank { "(empty)" }, output.isError)
    }
}
