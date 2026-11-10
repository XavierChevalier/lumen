package app.lumen.core.llm

import kotlinx.serialization.json.JsonObject

enum class Role { USER, ASSISTANT }

sealed interface ContentBlock {
    data class Text(val text: String) : ContentBlock

    data class ToolUse(val id: String, val name: String, val input: JsonObject) : ContentBlock

    data class ToolResult(
        val toolUseId: String,
        val content: String,
        val isError: Boolean = false,
    ) : ContentBlock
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
    val maxTokens: Int = 2048,
)

enum class StopReason { END_TURN, TOOL_USE, MAX_TOKENS, OTHER }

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

class LlmException(message: String, cause: Throwable? = null) : Exception(message, cause)
