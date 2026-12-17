package app.lumen.core.agent

import app.lumen.core.json.ToolInputException
import app.lumen.core.llm.ChatMessage
import app.lumen.core.llm.ContentBlock
import app.lumen.core.llm.LlmClient
import app.lumen.core.llm.LlmRequest
import app.lumen.core.llm.LlmResponse
import app.lumen.core.llm.Role
import app.lumen.core.llm.StopReason
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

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
        // Built once: the steps of a turn must send the same prompt (the model's reasoning is only
        // valid against the prompt it was produced with, and an identical prefix is served from cache).
        val system = systemPrompt()
        val transcript = history.toMutableList()

        repeat(maxSteps) { step ->
            if (step > 0) onEvent(AgentEvent.StepCompleted)
            val response = llm.complete(
                LlmRequest(system = system, messages = transcript, tools = registry.specs),
            ) { delta -> onEvent(AgentEvent.TextDelta(delta)) }

            val calls = response.toolUses
            if (response.stopReason != StopReason.TOOL_USE || calls.isEmpty()) {
                return conclude(history, transcript, response, onEvent)
            }
            transcript += ChatMessage(Role.ASSISTANT, response.content)
            val results = calls.map { call -> execute(registry, call, onEvent) }
            transcript += ChatMessage(Role.USER, results)
        }
        val fallback = "Je me suis arrêté après $maxSteps étapes sans terminer."
        transcript += ChatMessage.assistant(fallback)
        return AgentResult(transcript, fallback)
    }

    /**
     * Ends the turn on a response that calls no tool, or whose tool calls must not run (cut off,
     * refused). The user always gets a sentence, and the transcript always ends on plain text: a
     * tool call left without its result would make the API reject every following request.
     */
    private suspend fun conclude(
        history: List<ChatMessage>,
        transcript: List<ChatMessage>,
        response: LlmResponse,
        onEvent: suspend (AgentEvent) -> Unit,
    ): AgentResult {
        val notice = when {
            response.stopReason == StopReason.REFUSAL -> REFUSED
            response.stopReason == StopReason.MAX_TOKENS -> CUT_OFF
            response.text.isBlank() -> NO_ANSWER
            else -> null
        }
        notice?.let { onEvent(AgentEvent.TextDelta(if (response.text.isBlank()) it else " $it")) }
        // A refused request is forgotten: kept in memory, it could get the next ones refused too.
        if (response.stopReason == StopReason.REFUSAL) return AgentResult(history.dropLast(1), REFUSED)

        val finalText = listOfNotNull(response.text.takeIf { it.isNotBlank() }, notice).joinToString(" ")
        return AgentResult(transcript + ChatMessage.assistant(finalText), finalText)
    }

    private suspend fun execute(
        registry: ToolRegistry,
        call: ContentBlock.ToolUse,
        onEvent: suspend (AgentEvent) -> Unit,
    ): ContentBlock.ToolResult {
        call.invalidInput?.let { raw ->
            val content = buildJsonObject { put("INVALID_JSON", raw) }.toString()
            return ContentBlock.ToolResult(call.id, content, isError = true)
        }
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

    private companion object {
        const val REFUSED = "Je ne peux pas répondre à cette demande."
        const val CUT_OFF = "Ma réponse a été coupée parce qu'elle était trop longue. Demande-moi plus court."
        const val NO_ANSWER = "Je n'ai pas obtenu de réponse. Réessaie."
    }
}
