package app.lumen.core.testing

import app.lumen.core.agent.AssistantTool
import app.lumen.core.agent.Sensitivity
import app.lumen.core.agent.ToolOutput
import app.lumen.core.json.objectSchema
import app.lumen.core.llm.ContentBlock
import app.lumen.core.llm.LlmClient
import app.lumen.core.llm.LlmRequest
import app.lumen.core.llm.LlmResponse
import app.lumen.core.llm.StopReason
import app.lumen.core.llm.ToolSpec
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Scripted LLM: returns queued responses, records requests. */
class ScriptedLlm(vararg responses: LlmResponse) : LlmClient {
    private val queue = ArrayDeque(responses.toList())
    val requests = mutableListOf<LlmRequest>()

    override suspend fun complete(request: LlmRequest, onTextDelta: suspend (String) -> Unit): LlmResponse {
        requests += request.copy(messages = request.messages.toList())
        val next = queue.removeFirst()
        next.text.takeIf { it.isNotEmpty() }?.let { onTextDelta(it) }
        return next
    }

    companion object {
        fun text(t: String) = LlmResponse(listOf(ContentBlock.Text(t)), StopReason.END_TURN)

        fun toolCall(id: String, name: String, vararg args: Pair<String, String>) = LlmResponse(
            listOf(ContentBlock.ToolUse(id, name, JsonObject(args.associate { it.first to JsonPrimitive(it.second) }))),
            StopReason.TOOL_USE,
        )
    }
}

class RecordingTool(
    name: String,
    private val sensitivity: Sensitivity = Sensitivity.SAFE,
    private val result: (JsonObject) -> ToolOutput = { ToolOutput.ok("done") },
) : AssistantTool {
    val calls = mutableListOf<JsonObject>()
    override val spec = ToolSpec(name, "fake $name", objectSchema { })

    override fun sensitivity(input: JsonObject) = sensitivity

    override fun describe(input: JsonObject) = "label:${spec.name}"

    override suspend fun execute(input: JsonObject): ToolOutput {
        calls += input
        return result(input)
    }
}
