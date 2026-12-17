package app.lumen.core.llm.anthropic

import app.lumen.core.json.asObjectOrNull
import app.lumen.core.json.stringValue
import app.lumen.core.llm.ContentBlock
import app.lumen.core.llm.LlmResponse
import app.lumen.core.llm.StopReason
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/**
 * Folds Anthropic Messages API server-sent events into an [LlmResponse].
 * Pure state machine: feed raw SSE lines, read [result] at the end.
 *
 * Event and block types it does not know are skipped: the API adds new ones without notice.
 */
class AnthropicStreamAccumulator(private val onTextDelta: suspend (String) -> Unit) {
    private sealed interface Partial {
        class Text(val sb: StringBuilder = StringBuilder()) : Partial

        class Tool(
            val id: String,
            val name: String,
            val initialInput: JsonObject?,
            val json: StringBuilder = StringBuilder(),
        ) : Partial

        /** `thinking` (text and signature arrive as deltas) or `redacted_thinking` (arrives whole). */
        class Thinking(
            val start: JsonObject,
            val thinking: StringBuilder = StringBuilder(),
            val signature: StringBuilder = StringBuilder(),
        ) : Partial
    }

    private val blocks = sortedMapOf<Int, Partial>()
    private var stopReason: StopReason? = null

    /** False until the API has said why it stopped: a stream that ends before that was cut short. */
    val complete: Boolean
        get() = stopReason != null

    suspend fun feed(line: String) {
        if (!line.startsWith("data:")) return
        val payload = line.removePrefix("data:").trim()
        if (payload.isEmpty() || payload == "[DONE]") return
        val event = parse(payload).asObjectOrNull() ?: return
        val index = (event["index"] as? JsonPrimitive)?.intOrNull ?: 0

        when (event["type"].stringValue()) {
            "content_block_start" -> event["content_block"].asObjectOrNull()?.let { start(index, it) }
            "content_block_delta" -> event["delta"].asObjectOrNull()?.let { delta(index, it) }
            "message_delta" ->
                event["delta"].asObjectOrNull()?.get("stop_reason").stringValue()
                    ?.let { stopReason = it.toStopReason() }
            "error" -> throw AnthropicStreamError(AnthropicError.parse(payload))
        }
    }

    private fun parse(payload: String): JsonElement = try {
        Json.parseToJsonElement(payload)
    } catch (_: SerializationException) {
        throw AnthropicStreamCut("unreadable stream event: ${payload.take(80)}")
    }

    private fun start(index: Int, block: JsonObject) {
        when (block["type"].stringValue()) {
            "text" -> blocks[index] = Partial.Text(StringBuilder(block["text"].stringValue().orEmpty()))
            "tool_use" ->
                blocks[index] = Partial.Tool(
                    id = block["id"].stringValue().orEmpty(),
                    name = block["name"].stringValue().orEmpty(),
                    initialInput = block["input"].asObjectOrNull(),
                )
            "thinking", "redacted_thinking" -> blocks[index] = Partial.Thinking(block)
        }
    }

    private suspend fun delta(index: Int, delta: JsonObject) {
        when (val partial = blocks[index]) {
            is Partial.Text -> delta["text"].stringValue()?.let {
                partial.sb.append(it)
                onTextDelta(it)
            }
            is Partial.Tool -> delta["partial_json"].stringValue()?.let { partial.json.append(it) }
            is Partial.Thinking -> {
                delta["thinking"].stringValue()?.let { partial.thinking.append(it) }
                delta["signature"].stringValue()?.let { partial.signature.append(it) }
            }
            null -> Unit
        }
    }

    fun result(): LlmResponse = LlmResponse(
        content = blocks.values.mapNotNull { partial ->
            when (partial) {
                is Partial.Text -> partial.sb.toString().takeIf { it.isNotEmpty() }?.let(ContentBlock::Text)
                is Partial.Tool -> partial.toBlock()
                is Partial.Thinking -> partial.toBlock()
            }
        },
        stopReason = stopReason ?: StopReason.OTHER,
    )

    /**
     * The input is usable only if the streamed fragments add up to a JSON object. Anything else
     * (cut by the token limit, malformed) is kept as text so the caller can refuse to run the tool.
     */
    private fun Partial.Tool.toBlock(): ContentBlock.ToolUse {
        val raw = json.toString()
        if (raw.isBlank()) return ContentBlock.ToolUse(id, name, initialInput ?: JsonObject(emptyMap()))
        val input = try {
            Json.parseToJsonElement(raw).asObjectOrNull()
        } catch (_: SerializationException) {
            null
        }
        return if (input != null) {
            ContentBlock.ToolUse(id, name, input)
        } else {
            ContentBlock.ToolUse(id, name, JsonObject(emptyMap()), invalidInput = raw)
        }
    }

    /** Rebuilt as a non-streamed response would carry it: the API only takes it back unmodified. */
    private fun Partial.Thinking.toBlock(): ContentBlock.Thinking {
        if (start["type"].stringValue() != "thinking") return ContentBlock.Thinking(start)
        return ContentBlock.Thinking(
            JsonObject(
                start + mapOf(
                    "thinking" to JsonPrimitive(start["thinking"].stringValue().orEmpty() + thinking),
                    "signature" to JsonPrimitive(start["signature"].stringValue().orEmpty() + signature),
                ),
            ),
        )
    }

    private fun String.toStopReason() = when (this) {
        "end_turn", "stop_sequence" -> StopReason.END_TURN
        "tool_use" -> StopReason.TOOL_USE
        "max_tokens", "model_context_window_exceeded" -> StopReason.MAX_TOKENS
        "refusal" -> StopReason.REFUSAL
        else -> StopReason.OTHER
    }
}
