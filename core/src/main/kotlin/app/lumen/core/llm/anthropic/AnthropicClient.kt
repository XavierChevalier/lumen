package app.lumen.core.llm.anthropic

import app.lumen.core.http.HttpException
import app.lumen.core.http.HttpRequest
import app.lumen.core.http.HttpTransport
import app.lumen.core.jeeves.JeevesConfig
import app.lumen.core.llm.ChatMessage
import app.lumen.core.llm.ContentBlock
import app.lumen.core.llm.LlmClient
import app.lumen.core.llm.LlmException
import app.lumen.core.llm.LlmRequest
import app.lumen.core.llm.LlmResponse
import app.lumen.core.llm.Role
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.IOException
import java.io.InterruptedIOException

/** Who answers at [AnthropicConfig.baseUrl]: it decides how the credential is sent and how failures are worded. */
enum class ClaudeAccess {
    /** api.anthropic.com, paid per token with an API key. */
    API_KEY,

    /** The Lumen gateway of a Jeeves server: Claude Code on the owner's Claude subscription, behind a token. */
    JEEVES,
}

data class AnthropicConfig(
    /** The API key or, with [ClaudeAccess.JEEVES], the token of the gateway. */
    val apiKey: String,
    val model: String = DEFAULT_MODEL,
    val baseUrl: String = "https://api.anthropic.com",
    /**
     * `output_config.effort`. The API default (`high`) makes current models think before almost
     * every reply, which delays the first spoken word; `low` is the documented starting point for
     * chat and latency-sensitive use. `null` sends nothing (Claude Sonnet 4.5, Haiku 4.5 and older
     * models reject the parameter).
     */
    val effort: String? = DEFAULT_EFFORT,
    val access: ClaudeAccess = ClaudeAccess.API_KEY,
    /** Asked instead, for the same question, when [baseUrl] cannot be reached or is out of order. */
    val fallback: AnthropicConfig? = null,
) {
    companion object {
        const val DEFAULT_MODEL = "claude-sonnet-5-5"
        const val DEFAULT_EFFORT = "low"

        /** Jeeves when it is set up, with the API key (if there is one) behind it; the API key alone otherwise. */
        fun of(model: String, apiKey: String, jeeves: JeevesConfig): AnthropicConfig {
            val direct = AnthropicConfig(apiKey = apiKey, model = model)
            if (!jeeves.isConfigured) return direct
            return AnthropicConfig(
                apiKey = jeeves.token,
                model = model,
                baseUrl = jeeves.baseUrl.trim(),
                access = ClaudeAccess.JEEVES,
                fallback = direct.takeIf { apiKey.isNotBlank() },
            )
        }
    }
}

/**
 * One streaming `POST /v1/messages` per call, with what a voice assistant on mobile data needs
 * around it: prompt caching, a short retry of transient failures, errors as speakable sentences.
 *
 * [pause] waits between two attempts; tests inject it to run without sleeping.
 */
class AnthropicClient(
    private val transport: HttpTransport,
    private val pause: suspend (Long) -> Unit = { delay(it) },
    private val config: () -> AnthropicConfig,
) : LlmClient {
    /** Turned off for good once the API has rejected a request because of the reasoning it replayed. */
    @Volatile
    private var replayThinking = true

    override suspend fun complete(
        request: LlmRequest,
        onTextDelta: suspend (String) -> Unit,
    ): LlmResponse {
        var cfg = config()
        if (cfg.apiKey.isBlank()) throw LlmException("Clé API Anthropic manquante (Réglages).")
        var withThinking = replayThinking && request.messages.hasThinkingToReplay()
        var droppedThinking = false
        var spoken = false
        var retries = 0

        while (true) {
            val accumulator = AnthropicStreamAccumulator {
                spoken = true
                onTextDelta(it)
            }
            val failure = try {
                transport.stream(httpRequest(cfg, request, withThinking)) { accumulator.feed(it) }
                if (accumulator.complete) {
                    if (droppedThinking) replayThinking = false
                    return accumulator.result()
                }
                Failure(CUT_SHORT, "stream ended before message_delta", transient = true)
            } catch (e: HttpException) {
                val error = AnthropicError.of(e, cfg.access)
                if (e.code == 400 && withThinking) {
                    // Documented recovery when replayed reasoning is refused: send it again without.
                    withThinking = false
                    droppedThinking = true
                    continue
                }
                Failure(error.userMessage, error.detail, error.transient, error.retryAfterMillis, e, outOfOrder = e.code >= 500)
            } catch (e: AnthropicStreamError) {
                val error = e.error.copy(access = cfg.access)
                Failure(error.userMessage, error.detail, error.transient, cause = e)
            } catch (e: AnthropicStreamCut) {
                Failure(CUT_SHORT, e.message, transient = true, cause = e)
            } catch (e: IOException) {
                // A cancelled call fails with an IOException too: that is not a network error.
                currentCoroutineContext().ensureActive()
                val jeeves = cfg.access == ClaudeAccess.JEEVES
                when {
                    spoken -> Failure(CUT_SHORT, e.toString(), transient = false, cause = e)
                    // It has already waited for the whole timeout: not again.
                    e is InterruptedIOException -> Failure(
                        if (jeeves) JEEVES_TOO_SLOW else TOO_SLOW,
                        e.toString(),
                        transient = false,
                        cause = e,
                        outOfOrder = true,
                    )
                    else -> Failure(
                        if (jeeves) JEEVES_UNREACHABLE else NO_CONNECTION,
                        e.toString(),
                        transient = true,
                        cause = e,
                        outOfOrder = true,
                    )
                }
            }

            // Jeeves is a home server behind a VPN: when it is not there, the question is not lost
            // while another way to Claude is set up. Out of order means nothing has been said yet,
            // so nothing is said twice.
            val fallback = cfg.fallback
            if (failure.outOfOrder && fallback != null) {
                cfg = fallback
                retries = 0
                continue
            }

            // Text already shown and read aloud cannot be taken back: from then on, no second attempt.
            val wait = BACKOFF_MILLIS.getOrNull(retries)?.let { maxOf(it, failure.retryAfterMillis ?: 0) }
            if (spoken || !failure.transient || wait == null || wait > MAX_WAIT_MILLIS) {
                throw LlmException(failure.message, failure.cause, failure.detail)
            }
            retries++
            pause(wait)
        }
    }

    private class Failure(
        val message: String,
        val detail: String?,
        val transient: Boolean,
        val retryAfterMillis: Long? = null,
        val cause: Throwable? = null,
        /** The server could not be reached or is broken, as opposed to having refused the request. */
        val outOfOrder: Boolean = false,
    )

    private fun httpRequest(cfg: AnthropicConfig, request: LlmRequest, withThinking: Boolean) = HttpRequest(
        method = "POST",
        url = "${cfg.baseUrl.trimEnd('/')}/v1/messages",
        headers = mapOf(
            when (cfg.access) {
                ClaudeAccess.API_KEY -> "x-api-key" to cfg.apiKey
                ClaudeAccess.JEEVES -> "authorization" to "Bearer ${cfg.apiKey}"
            },
            "anthropic-version" to API_VERSION,
            "content-type" to "application/json",
            "accept" to "text/event-stream",
        ),
        body = encode(request, cfg, withThinking).toString(),
    )

    /**
     * Two cache breakpoints. The API renders tools, then system, then messages, and caches by
     * prefix: the one on the last tool keeps the tool definitions (most of the prompt) cached
     * whatever changes after them, the one on the last message block lets each step of a tool
     * loop re-read everything the previous step sent.
     */
    internal fun encode(request: LlmRequest, cfg: AnthropicConfig, withThinking: Boolean = true): JsonObject =
        buildJsonObject {
            put("model", cfg.model)
            put("max_tokens", request.maxTokens)
            put("stream", true)
            cfg.effort?.takeIf { it.isNotBlank() }?.let { effort ->
                putJsonObject("output_config") { put("effort", effort) }
            }
            put("system", request.system)
            if (request.tools.isNotEmpty()) {
                putJsonArray("tools") {
                    request.tools.forEachIndexed { i, tool ->
                        add(
                            buildJsonObject {
                                put("name", tool.name)
                                put("description", tool.description)
                                put("input_schema", tool.inputSchema)
                                if (i == request.tools.lastIndex) put("cache_control", EPHEMERAL)
                            },
                        )
                    }
                }
            }
            val turnStart = request.messages.currentTurnStart()
            putJsonArray("messages") {
                request.messages.forEachIndexed { i, message ->
                    add(
                        encode(
                            message,
                            withThinking = withThinking && i > turnStart,
                            cacheBreakpoint = i == request.messages.lastIndex,
                        ),
                    )
                }
            }
        }

    private fun encode(message: ChatMessage, withThinking: Boolean, cacheBreakpoint: Boolean): JsonObject {
        val blocks = message.content.mapNotNull { block ->
            when (block) {
                is ContentBlock.Text -> buildJsonObject {
                    put("type", "text")
                    put("text", block.text)
                }
                is ContentBlock.ToolUse -> buildJsonObject {
                    put("type", "tool_use")
                    put("id", block.id)
                    put("name", block.name)
                    put("input", block.input)
                }
                is ContentBlock.ToolResult -> buildJsonObject {
                    put("type", "tool_result")
                    put("tool_use_id", block.toolUseId)
                    put("content", block.content)
                    if (block.isError) put("is_error", true)
                }
                is ContentBlock.Thinking -> block.raw.takeIf { withThinking }
            }
        }
        return buildJsonObject {
            put("role", if (message.role == Role.USER) "user" else "assistant")
            putJsonArray("content") {
                blocks.forEachIndexed { i, block ->
                    add(if (cacheBreakpoint && i == blocks.lastIndex) JsonObject(block + CACHE_CONTROL) else block)
                }
            }
        }
    }

    private companion object {
        const val API_VERSION = "2023-06-01"

        /** Waits before the second and the third attempt; there is no fourth. */
        val BACKOFF_MILLIS = listOf(500L, 1_500L)

        /** A `retry-after` longer than this is not worth keeping someone waiting in silence for. */
        const val MAX_WAIT_MILLIS = 4_000L

        val EPHEMERAL = buildJsonObject { put("type", "ephemeral") }
        val CACHE_CONTROL = "cache_control" to EPHEMERAL

        const val NO_CONNECTION = "Pas de connexion à Claude. Vérifie le réseau, puis réessaie."
        const val TOO_SLOW = "Claude met trop de temps à répondre. Réessaie dans un instant."
        const val CUT_SHORT = "La réponse de Claude a été coupée en route. Réessaie."
        const val JEEVES_UNREACHABLE = "Jeeves est injoignable. Vérifie que Tailscale est actif, puis réessaie."
        const val JEEVES_TOO_SLOW = "Jeeves met trop de temps à répondre. Réessaie dans un instant."

        /**
         * A tool loop is one assistant turn, opened by the last message the user wrote: reasoning
         * has to go back with the tool results of that turn, and only of that one. Earlier turns
         * go without, so that nothing else changing since (the time in the system prompt, the
         * tools, trimmed history) can invalidate it.
         */
        fun List<ChatMessage>.currentTurnStart(): Int =
            indexOfLast { it.role == Role.USER && it.content.none { block -> block is ContentBlock.ToolResult } }

        fun List<ChatMessage>.hasThinkingToReplay(): Boolean =
            drop(currentTurnStart() + 1).any { it.content.any { block -> block is ContentBlock.Thinking } }
    }
}
