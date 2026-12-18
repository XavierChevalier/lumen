package app.lumen.core.llm.anthropic

import app.lumen.core.http.HttpException
import app.lumen.core.json.objectSchema
import app.lumen.core.json.parseObject
import app.lumen.core.llm.ChatMessage
import app.lumen.core.llm.ContentBlock
import app.lumen.core.llm.LlmException
import app.lumen.core.llm.LlmRequest
import app.lumen.core.llm.Role
import app.lumen.core.llm.ToolSpec
import app.lumen.core.testing.FakeHttpTransport
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test
import java.io.IOException
import java.net.SocketTimeoutException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AnthropicClientTest {
    private val answer = listOf(
        """data: {"type":"content_block_start","index":0,"content_block":{"type":"text","text":""}}""",
        """data: {"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"ok"}}""",
        """data: {"type":"message_delta","delta":{"stop_reason":"end_turn"}}""",
    )
    private val transport = FakeHttpTransport()
    private val waits = mutableListOf<Long>()
    private val client = client()
    private val hello = LlmRequest("s", listOf(ChatMessage.user("salut")))

    private fun client(effort: String? = AnthropicConfig.DEFAULT_EFFORT) = AnthropicClient(
        transport = transport,
        pause = { waits += it },
        config = { AnthropicConfig(apiKey = "sk-test", model = "claude-test", effort = effort) },
    )

    private fun apiError(status: Int, type: String, headers: Map<String, String> = emptyMap(), code: String? = null) =
        HttpException(
            status,
            """{"type":"error","error":{"type":"$type","message":"Technical words"""" +
                (code?.let { ""","details":{"error_code":"$it"}""" } ?: "") +
                """},"request_id":"req_42"}""",
            headers,
        )

    private fun sentBody(index: Int = 0) = parseObject(transport.requests[index].body!!)

    private val thinking = ContentBlock.Thinking(
        JsonObject(
            mapOf(
                "type" to JsonPrimitive("thinking"),
                "thinking" to JsonPrimitive(""),
                "signature" to JsonPrimitive("sig-1"),
            ),
        ),
    )
    private val toolLoop = listOf(
        ChatMessage.user("éteins le salon"),
        ChatMessage(Role.ASSISTANT, listOf(thinking, ContentBlock.ToolUse("id1", "t", JsonObject(emptyMap())))),
        ChatMessage(Role.USER, listOf(ContentBlock.ToolResult("id1", "done"))),
    )

    private fun JsonObject.blockTypes(): List<List<String>> = this["messages"]!!.jsonArray.map { message ->
        message.jsonObject["content"]!!.jsonArray.map { it.jsonObject["type"]!!.jsonPrimitive.content }
    }

    @Test
    fun `sends headers, model, system, tools and streaming flag`() = runTest {
        transport.onStream("/v1/messages", answer)
        client.complete(
            LlmRequest(
                system = "sys",
                messages = listOf(ChatMessage.user("salut")),
                tools = listOf(ToolSpec("t", "desc", objectSchema { string("a", "b") })),
                maxTokens = 512,
            ),
        ) {}

        val req = transport.requests.single()
        assertEquals("POST", req.method)
        assertEquals("https://api.anthropic.com/v1/messages", req.url)
        assertEquals("sk-test", req.headers["x-api-key"])
        assertEquals("2023-06-01", req.headers["anthropic-version"])

        val body = parseObject(req.body!!)
        assertEquals("claude-test", body["model"]!!.jsonPrimitive.content)
        assertEquals("sys", body["system"]!!.jsonPrimitive.content)
        assertEquals(true, body["stream"]!!.jsonPrimitive.boolean)
        assertEquals("512", body["max_tokens"]!!.jsonPrimitive.content)
        val tool = body["tools"]!!.jsonArray.single().jsonObject
        assertEquals("t", tool["name"]!!.jsonPrimitive.content)
        assertEquals("object", tool["input_schema"]!!.jsonObject["type"]!!.jsonPrimitive.content)
    }

    @Test
    fun `serializes tool_use and tool_result blocks`() = runTest {
        transport.onStream("/v1/messages", answer)
        val input = JsonObject(mapOf("x" to JsonPrimitive(1)))
        client.complete(
            LlmRequest(
                system = "s",
                messages = listOf(
                    ChatMessage.user("go"),
                    ChatMessage(Role.ASSISTANT, listOf(ContentBlock.ToolUse("id1", "t", input))),
                    ChatMessage(Role.USER, listOf(ContentBlock.ToolResult("id1", "done", isError = true))),
                ),
            ),
        ) {}

        val messages = sentBody()["messages"]!!.jsonArray
        val toolUse = messages[1].jsonObject["content"]!!.jsonArray.single().jsonObject
        assertEquals("tool_use", toolUse["type"]!!.jsonPrimitive.content)
        assertEquals(input, toolUse["input"])
        val result = messages[2].jsonObject["content"]!!.jsonArray.single().jsonObject
        assertEquals("tool_result", result["type"]!!.jsonPrimitive.content)
        assertEquals("id1", result["tool_use_id"]!!.jsonPrimitive.content)
        assertEquals(true, result["is_error"]!!.jsonPrimitive.boolean)
    }

    @Test
    fun `omits tools key when no tools are given`() = runTest {
        transport.onStream("/v1/messages", answer)
        client.complete(hello) {}
        assertEquals(null, sentBody()["tools"])
    }

    @Test
    fun `returns streamed response`() = runTest {
        transport.onStream("/v1/messages", answer)
        val r = client.complete(hello) {}
        assertEquals("ok", r.text)
    }

    // region Prompt caching, effort

    @Test
    fun `marks the tool definitions and the conversation so far as cacheable`() = runTest {
        transport.onStream("/v1/messages", answer)
        val schema = objectSchema { }
        client.complete(
            LlmRequest(
                system = "s",
                messages = listOf(
                    ChatMessage.user("go"),
                    ChatMessage(Role.ASSISTANT, listOf(ContentBlock.ToolUse("id1", "t", JsonObject(emptyMap())))),
                    ChatMessage(
                        Role.USER,
                        listOf(ContentBlock.ToolResult("id1", "one"), ContentBlock.ToolResult("id2", "two")),
                    ),
                ),
                tools = listOf(ToolSpec("first", "d", schema), ToolSpec("last", "d", schema)),
            ),
        ) {}

        val ephemeral = JsonObject(mapOf("type" to JsonPrimitive("ephemeral")))
        val tools = sentBody()["tools"]!!.jsonArray.map { it.jsonObject["cache_control"] }
        assertEquals(listOf(null, ephemeral), tools)
        val blocks = sentBody()["messages"]!!.jsonArray.flatMap { message ->
            message.jsonObject["content"]!!.jsonArray.map { it.jsonObject["cache_control"] }
        }
        assertEquals(listOf(null, null, null, ephemeral), blocks)
    }

    @Test
    fun `asks for low effort unless told otherwise`() = runTest {
        transport.onStream("/v1/messages", answer)

        client.complete(hello) {}
        client(effort = null).complete(hello) {}

        assertEquals("low", sentBody(0)["output_config"]!!.jsonObject["effort"]!!.jsonPrimitive.content)
        assertNull(sentBody(1)["output_config"])
    }

    // endregion

    // region Reasoning blocks

    @Test
    fun `sends reasoning back unchanged with the tool results of the turn in progress`() = runTest {
        transport.onStream("/v1/messages", answer)

        client.complete(LlmRequest("s", toolLoop)) {}

        val replayed = sentBody()["messages"]!!.jsonArray[1].jsonObject["content"]!!.jsonArray
        assertEquals(JsonArray(listOf(thinking.raw)), JsonArray(replayed.take(1)))
        assertEquals(
            listOf(listOf("text"), listOf("thinking", "tool_use"), listOf("tool_result")),
            sentBody().blockTypes(),
        )
    }

    @Test
    fun `leaves the reasoning of earlier turns out`() = runTest {
        transport.onStream("/v1/messages", answer)

        val nextTurn = toolLoop + ChatMessage.assistant("C'est éteint.") + ChatMessage.user("merci")
        client.complete(LlmRequest("s", nextTurn)) {}

        assertEquals(
            listOf(listOf("text"), listOf("tool_use"), listOf("tool_result"), listOf("text"), listOf("text")),
            sentBody().blockTypes(),
        )
    }

    @Test
    fun `a request refused with its reasoning is sent again without it, and so are the next ones`() = runTest {
        transport
            .onStreamFailure("/v1/messages", apiError(400, "invalid_request_error"))
            .onStream("/v1/messages", answer)

        val first = client.complete(LlmRequest("s", toolLoop)) {}
        client.complete(LlmRequest("s", toolLoop)) {}

        assertEquals("ok", first.text)
        assertEquals(3, transport.requests.size)
        assertEquals("thinking", sentBody(0).blockTypes()[1].first())
        assertEquals(listOf("tool_use"), sentBody(1).blockTypes()[1])
        assertEquals(listOf("tool_use"), sentBody(2).blockTypes()[1])
        assertEquals(emptyList(), waits)
    }

    // endregion

    // region Transient failures

    @Test
    fun `an overloaded API is tried again and the answer comes through`() = runTest {
        transport
            .onStreamFailure("/v1/messages", apiError(529, "overloaded_error"))
            .onStream("/v1/messages", answer)

        val response = client.complete(hello) {}

        assertEquals("ok", response.text)
        assertEquals(2, transport.requests.size)
        assertEquals(listOf(500L), waits)
    }

    @Test
    fun `a failure that lasts ends after three attempts with a sentence to say, details apart`() = runTest {
        transport.onStreamFailure("/v1/messages", apiError(529, "overloaded_error"))

        val error = assertFailsWith<LlmException> { client.complete(hello) {} }

        assertEquals(3, transport.requests.size)
        assertEquals(listOf(500L, 1_500L), waits)
        assertEquals("Claude est surchargé en ce moment. Réessaie dans un instant.", error.message)
        assertEquals("Anthropic HTTP 529 overloaded_error: Technical words (req_42)", error.detail)
    }

    @Test
    fun `a rate limit waits as long as the API asks before the next attempt`() = runTest {
        transport
            .onStreamFailure("/v1/messages", apiError(429, "rate_limit_error", mapOf("retry-after" to "3")))
            .onStream("/v1/messages", answer)

        client.complete(hello) {}

        assertEquals(listOf(3_000L), waits)
    }

    @Test
    fun `a rate limit that asks for a long wait fails at once and says when to come back`() = runTest {
        transport.onStreamFailure("/v1/messages", apiError(429, "rate_limit_error", mapOf("retry-after" to "30")))

        val error = assertFailsWith<LlmException> { client.complete(hello) {} }

        assertEquals(1, transport.requests.size)
        assertEquals(emptyList(), waits)
        assertEquals("Trop de demandes à Claude pour l'instant. Réessaie dans 30 secondes.", error.message)
    }

    @Test
    fun `a reached spend limit is not tried again and is named`() = runTest {
        transport.onStreamFailure(
            "/v1/messages",
            apiError(429, "rate_limit_error", code = "enforced_spend_limit_reached"),
        )

        val error = assertFailsWith<LlmException> { client.complete(hello) {} }

        assertEquals(1, transport.requests.size)
        assertTrue(error.message!!.startsWith("Le plafond de dépense du compte Anthropic est atteint."))
    }

    @Test
    fun `the API saying a retry is pointless is believed`() = runTest {
        transport.onStreamFailure("/v1/messages", apiError(500, "api_error", mapOf("x-should-retry" to "false")))

        assertFailsWith<LlmException> { client.complete(hello) {} }

        assertEquals(1, transport.requests.size)
    }

    @Test
    fun `errors only the user can fix are not tried again and say what to do`() = runTest {
        val expected = mapOf(
            apiError(401, "authentication_error") to "La clé API Anthropic est refusée. Vérifie-la dans les réglages.",
            apiError(402, "billing_error") to "Vérifie-le dans la console Anthropic.",
            apiError(403, "permission_error") to "Vérifie la clé et le modèle dans les réglages.",
            apiError(404, "not_found_error") to "Corrige son nom dans les réglages.",
            apiError(400, "invalid_request_error") to "vérifie le modèle dans les réglages.",
            // What a CDN in front of the API answers: no JSON, only the status to go by.
            HttpException(413, "<html>Payload Too Large</html>") to "Réessaie avec une demande plus courte.",
        )
        expected.forEach { (failure, advice) ->
            val transport = FakeHttpTransport().onStreamFailure("/v1/messages", failure)
            val client = AnthropicClient(transport, pause = { waits += it }) { AnthropicConfig("sk-test") }

            val error = assertFailsWith<LlmException> { client.complete(hello) {} }

            assertEquals(1, transport.requests.size, "attempts on ${failure.code}")
            assertTrue(error.message!!.endsWith(advice), "${failure.code}: ${error.message}")
            assertFalse(error.message!!.contains(Regex("""\d{3}|[{}"]|Technical|html""")), error.message)
            assertTrue(error.detail!!.contains(failure.code.toString()))
        }
        assertEquals(emptyList(), waits)
    }

    @Test
    fun `an account without credit is told to add credit, not to check the model`() = runTest {
        // Word for word what the API answered on the phone: a 400 "invalid_request_error", not a billing error.
        val outOfCredit = HttpException(
            400,
            """{"type":"error","error":{"type":"invalid_request_error","message":"Your credit balance is too low """ +
                """to access the Anthropic API. Please go to Plans & Billing to upgrade or purchase credits."},""" +
                """"request_id":"req_011abc"}""",
        )
        transport.onStreamFailure("/v1/messages", outOfCredit)

        val error = assertFailsWith<LlmException> { client.complete(hello) {} }

        assertEquals(
            "Le compte Anthropic n'a plus de crédit ou a un problème de paiement. Vérifie-le dans la console Anthropic.",
            error.message,
        )
        assertEquals(1, transport.requests.size)
    }

    @Test
    fun `a lost connection is tried again while nothing has been said yet`() = runTest {
        transport
            .onStreamFailure("/v1/messages", IOException("Connection reset"))
            .onStream("/v1/messages", answer)

        val response = client.complete(hello) {}

        assertEquals("ok", response.text)
        assertEquals(listOf(500L), waits)
    }

    @Test
    fun `no connection at all ends with a sentence about the network`() = runTest {
        transport.onStreamFailure("/v1/messages", IOException("Unable to resolve host"))

        val error = assertFailsWith<LlmException> { client.complete(hello) {} }

        assertEquals(3, transport.requests.size)
        assertEquals("Pas de connexion à Claude. Vérifie le réseau, puis réessaie.", error.message)
    }

    @Test
    fun `a request that timed out is not sent again`() = runTest {
        transport.onStreamFailure("/v1/messages", SocketTimeoutException("timeout"))

        val error = assertFailsWith<LlmException> { client.complete(hello) {} }

        assertEquals(1, transport.requests.size)
        assertEquals("Claude met trop de temps à répondre. Réessaie dans un instant.", error.message)
    }

    @Test
    fun `nothing is tried again once part of the answer has been delivered`() = runTest {
        transport.onStreamFailure("/v1/messages", IOException("Connection reset"), lines = answer.take(2))
        val heard = mutableListOf<String>()

        val error = assertFailsWith<LlmException> { client.complete(hello) { heard += it } }

        assertEquals(listOf("ok"), heard)
        assertEquals(1, transport.requests.size)
        assertEquals("La réponse de Claude a été coupée en route. Réessaie.", error.message)
    }

    @Test
    fun `an error event before any text is tried again like a failed request`() = runTest {
        transport
            .onStream(
                "/v1/messages",
                listOf(
                    """data: {"type":"message_start","message":{"id":"m1"}}""",
                    "event: error",
                    """data: {"type":"error","error":{"type":"overloaded_error","message":"Overloaded"}}""",
                ),
            )
            .onStream("/v1/messages", answer)

        val response = client.complete(hello) {}

        assertEquals("ok", response.text)
        assertEquals(2, transport.requests.size)
    }

    @Test
    fun `an error event after some text ends the answer with a sentence to say`() = runTest {
        transport.onStream(
            "/v1/messages",
            answer.take(2) + """data: {"type":"error","error":{"type":"overloaded_error","message":"Overloaded"}}""",
        )

        val error = assertFailsWith<LlmException> { client.complete(hello) {} }

        assertEquals(1, transport.requests.size)
        assertEquals("Claude est surchargé en ce moment. Réessaie dans un instant.", error.message)
        assertEquals("Anthropic overloaded_error: Overloaded", error.detail)
    }

    @Test
    fun `a stream that stops before the end is not taken for a complete answer`() = runTest {
        transport.onStream("/v1/messages", answer.take(2))

        val error = assertFailsWith<LlmException> { client.complete(hello) {} }

        assertEquals("La réponse de Claude a été coupée en route. Réessaie.", error.message)
    }

    @Test
    fun `cancelling during the wait between two attempts stops there`() = runTest {
        transport.onStreamFailure("/v1/messages", apiError(529, "overloaded_error"))
        val waiting = CompletableDeferred<Unit>()
        val client = AnthropicClient(transport, pause = { waiting.complete(Unit); Job().join() }) {
            AnthropicConfig("sk-test")
        }

        val call = launch { client.complete(hello) {} }
        waiting.await()
        call.cancel()
        call.join()

        assertTrue(call.isCancelled)
        assertEquals(1, transport.requests.size)
    }

    @Test
    fun `a cancelled call is not reported as a network error`() = runTest {
        lateinit var call: Job
        transport.onStream("/v1/messages") {
            call.cancel()
            throw IOException("Canceled")
        }
        var reported: LlmException? = null

        call = launch {
            try {
                client.complete(hello) {}
            } catch (e: LlmException) {
                reported = e
            }
        }
        call.join()

        assertNull(reported)
        assertEquals(1, transport.requests.size)
    }

    // endregion
}
