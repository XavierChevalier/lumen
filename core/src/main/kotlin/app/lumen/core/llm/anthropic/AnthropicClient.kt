package app.lumen.core.llm.anthropic

import app.lumen.core.http.HttpException
import app.lumen.core.http.HttpRequest
import app.lumen.core.http.HttpTransport
import app.lumen.core.llm.ChatMessage
import app.lumen.core.llm.ContentBlock
import app.lumen.core.llm.LlmClient
import app.lumen.core.llm.LlmException
import app.lumen.core.llm.LlmRequest
import app.lumen.core.llm.LlmResponse
import app.lumen.core.llm.Role
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.addJsonObject

data class AnthropicConfig(
    val apiKey: String,
    val model: String = DEFAULT_MODEL,
    val baseUrl: String = "https://api.anthropic.com",
) {
    companion object {
        const val DEFAULT_MODEL = "claude-sonnet-5-5"
    }
}

class AnthropicClient(
    private val transport: HttpTransport,
    private val config: () -> AnthropicConfig,
) : LlmClient {
    override suspend fun complete(
        request: LlmRequest,
        onTextDelta: suspend (String) -> Unit,
    ): LlmResponse {
        val cfg = config()
        if (cfg.apiKey.isBlank()) throw LlmException("Clé API Anthropic manquante (Réglages).")
        val accumulator = AnthropicStreamAccumulator(onTextDelta)
        try {
            transport.stream(
                HttpRequest(
                    method = "POST",
                    url = "${cfg.baseUrl.trimEnd('/')}/v1/messages",
                    headers = mapOf(
                        "x-api-key" to cfg.apiKey,
                        "anthropic-version" to API_VERSION,
                        "content-type" to "application/json",
                        "accept" to "text/event-stream",
                    ),
                    body = encode(request, cfg.model).toString(),
                ),
            ) { accumulator.feed(it) }
        } catch (e: HttpException) {
            throw LlmException("Anthropic ${e.code}: ${e.body.take(200)}", e)
        }
        return accumulator.result()
    }

    internal fun encode(request: LlmRequest, model: String): JsonObject = buildJsonObject {
        put("model", model)
        put("max_tokens", request.maxTokens)
        put("stream", true)
        put("system", request.system)
        if (request.tools.isNotEmpty()) {
            putJsonArray("tools") {
                request.tools.forEach { tool ->
                    addJsonObject {
                        put("name", tool.name)
                        put("description", tool.description)
                        put("input_schema", tool.inputSchema)
                    }
                }
            }
        }
        putJsonArray("messages") { request.messages.forEach { add(encode(it)) } }
    }

    private fun encode(message: ChatMessage): JsonObject = buildJsonObject {
        put("role", if (message.role == Role.USER) "user" else "assistant")
        putJsonArray("content") {
            message.content.forEach { block ->
                addJsonObject {
                    when (block) {
                        is ContentBlock.Text -> {
                            put("type", "text")
                            put("text", block.text)
                        }
                        is ContentBlock.ToolUse -> {
                            put("type", "tool_use")
                            put("id", block.id)
                            put("name", block.name)
                            put("input", block.input)
                        }
                        is ContentBlock.ToolResult -> {
                            put("type", "tool_result")
                            put("tool_use_id", block.toolUseId)
                            put("content", block.content)
                            if (block.isError) put("is_error", true)
                        }
                    }
                }
            }
        }
    }

    private companion object {
        const val API_VERSION = "2023-06-01"
    }
}
