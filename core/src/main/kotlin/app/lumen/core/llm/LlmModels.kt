package app.lumen.core.llm

import kotlinx.serialization.json.JsonObject

enum class Role { USER, ASSISTANT }

sealed interface ContentBlock {
    data class Text(val text: String) : ContentBlock

    /**
     * [invalidInput] holds what the model sent when it was not a JSON object (cut off, malformed):
     * [input] is then empty and the tool must not run.
     */
    data class ToolUse(
        val id: String,
        val name: String,
        val input: JsonObject,
        val invalidInput: String? = null,
    ) : ContentBlock

    data class ToolResult(
        val toolUseId: String,
        val content: String,
        val isError: Boolean = false,
    ) : ContentBlock

    /**
     * The model's reasoning, as the provider returned it. Opaque: it is never shown, only sent
     * back unchanged with the tool results of the turn that produced it.
     */
    data class Thinking(val raw: JsonObject) : ContentBlock
}

data class ChatMessage(val role: Role, val content: List<ContentBlock>) {
    val text: String
        get() = content.filterIsInstance<ContentBlock.Text>().joinToString("") { it.text }

    companion object {
        fun user(text: String) = ChatMessage(Role.USER, listOf(ContentBlock.Text(text)))

        fun assistant(text: String) = ChatMessage(Role.ASSISTANT, listOf(ContentBlock.Text(text)))
    }
}

data class ToolSpec(val name: String, val description: String, val inputSchema: JsonObject)

data class LlmRequest(
    val system: String,
    val messages: List<ChatMessage>,
    val tools: List<ToolSpec> = emptyList(),
    /** Ceiling for the whole reply, reasoning included: it is not a target, short answers stay short. */
    val maxTokens: Int = 16_000,
)

enum class StopReason {
    END_TURN,
    TOOL_USE,

    /** Cut off by the token ceiling or the context window: text is partial, tool calls must not run. */
    MAX_TOKENS,

    /** The model or its safety filters declined: whatever was produced is to be discarded. */
    REFUSAL,
    OTHER,
}

data class LlmResponse(val content: List<ContentBlock>, val stopReason: StopReason) {
    val text: String
        get() = content.filterIsInstance<ContentBlock.Text>().joinToString("") { it.text }

    val toolUses: List<ContentBlock.ToolUse>
        get() = content.filterIsInstance<ContentBlock.ToolUse>()
}

/** Port: any chat model able to do tool use. */
fun interface LlmClient {
    suspend fun complete(request: LlmRequest, onTextDelta: suspend (String) -> Unit): LlmResponse
}

/**
 * [message] is a short French sentence that can be shown and read aloud as is; [detail] carries
 * the technical side (status, error type, request id) for a log or a details line.
 */
class LlmException(
    message: String,
    cause: Throwable? = null,
    val detail: String? = null,
) : Exception(message, cause)
