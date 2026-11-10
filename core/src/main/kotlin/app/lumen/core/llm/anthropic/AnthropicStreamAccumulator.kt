package app.lumen.core.llm.anthropic

import app.lumen.core.json.LenientJson
import app.lumen.core.json.asObjectOrNull
import app.lumen.core.json.parseObject
import app.lumen.core.json.stringValue
import app.lumen.core.llm.ContentBlock
import app.lumen.core.llm.LlmException
import app.lumen.core.llm.LlmResponse
import app.lumen.core.llm.StopReason
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Folds Anthropic Messages API server-sent events into an [LlmResponse].
 * Pure state machine: feed raw SSE lines, read [result] at the end.
 */
class AnthropicStreamAccumulator(private val onTextDelta: suspend (String) -> Unit) {
    private sealed interface Partial {
        class Text(val sb: StringBuilder = StringBuilder()) : Partial

        class Tool(val id: String, val name: String, val json: StringBuilder = StringBuilder()) : Partial
    }

    private val blocks = sortedMapOf<Int, Partial>()
    private var stopReason = StopReason.OTHER

    suspend fun feed(line: String) {
        if (!line.startsWith("data:")) return
        val payload = line.removePrefix("data:").trim()
        if (payload.isEmpty() || payload == "[DONE]") return
        val event = LenientJson.parseToJsonElement(payload).asObjectOrNull() ?: return
        val index = event["index"]?.jsonPrimitive?.intOrNull ?: 0

        when (event["type"].stringValue()) {
            "content_block_start" -> start(index, event["content_block"]!!.jsonObject)
            "content_block_delta" -> delta(index, event["delta"]!!.jsonObject)
            "message_delta" ->
                event["delta"].asObjectOrNull()?.get("stop_reason").stringValue()
                    ?.let { stopReason = it.toStopReason() }
            "error" -> {
                val err = event["error"].asObjectOrNull()
                throw LlmException(
                    "${err?.get("type").stringValue() ?: "error"}: ${err?.get("message").stringValue()}",
                )
            }
        }
    }

    private fun start(index: Int, block: JsonObject) {
        when (block["type"].stringValue()) {
            "text" -> blocks[index] = Partial.Text(StringBuilder(block["text"].stringValue().orEmpty()))
            "tool_use" ->
                blocks[index] = Partial.Tool(
                    id = block["id"].stringValue().orEmpty(),
                    name = block["name"].stringValue().orEmpty(),
                )
        }
    }

    private suspend fun delta(index: Int, delta: JsonObject) {
        when (val partial = blocks[index]) {
            is Partial.Text -> delta["text"].stringValue()?.let {
                partial.sb.append(it)
                onTextDelta(it)
            }
            is Partial.Tool -> delta["partial_json"].stringValue()?.let { partial.json.append(it) }
            null -> Unit
        }
    }

    fun result(): LlmResponse = LlmResponse(
        content = blocks.values.mapNotNull { partial ->
            when (partial) {
                is Partial.Text -> partial.sb.toString().takeIf { it.isNotEmpty() }?.let(ContentBlock::Text)
                is Partial.Tool -> ContentBlock.ToolUse(partial.id, partial.name, parseObject(partial.json.toString()))
            }
        },
        stopReason = stopReason,
    )

    private fun String.toStopReason() = when (this) {
        "end_turn", "stop_sequence" -> StopReason.END_TURN
        "tool_use" -> StopReason.TOOL_USE
        "max_tokens" -> StopReason.MAX_TOKENS
        else -> StopReason.OTHER
    }
}
