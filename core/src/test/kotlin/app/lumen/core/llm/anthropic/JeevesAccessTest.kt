package app.lumen.core.llm.anthropic

import app.lumen.core.http.HttpException
import app.lumen.core.jeeves.JeevesConfig
import app.lumen.core.llm.ChatMessage
import app.lumen.core.llm.LlmException
import app.lumen.core.llm.LlmRequest
import app.lumen.core.testing.FakeHttpTransport
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.io.IOException
import java.net.SocketTimeoutException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Questions answered by Claude Code on a Jeeves server instead of the Anthropic API. */
class JeevesAccessTest {
    private val answer = listOf(
        """data: {"type":"content_block_start","index":0,"content_block":{"type":"text","text":""}}""",
        """data: {"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"ok"}}""",
        """data: {"type":"message_delta","delta":{"stop_reason":"end_turn"}}""",
    )
    private val transport = FakeHttpTransport()
    private val waits = mutableListOf<Long>()
    private val hello = LlmRequest("s", listOf(ChatMessage.user("salut")))
    private val jeeves = JeevesConfig(" https://jeeves.test/ ", "jeton")

    private fun client(apiKey: String = "", jeeves: JeevesConfig = this.jeeves) = AnthropicClient(
        transport = transport,
        pause = { waits += it },
        config = { AnthropicConfig.of(model = "claude-test", apiKey = apiKey, jeeves = jeeves) },
    )

    private fun jeevesError(status: Int, type: String, code: String? = null, headers: Map<String, String> = emptyMap()) =
        HttpException(
            status,
            """{"type":"error","error":{"type":"$type","message":"Technical words"""" +
                (code?.let { ""","details":{"error_code":"$it"}""" } ?: "") + "}}",
            headers,
        )

    @Test
    fun `a question goes to Jeeves with its token, not to Anthropic with the key`() = runTest {
        transport.onStream("/v1/messages", answer)

        val response = client(apiKey = "sk-test").complete(hello) {}

        val request = transport.requests.single()
        assertEquals("ok", response.text)
        assertEquals("https://jeeves.test/v1/messages", request.url)
        assertEquals("Bearer jeton", request.headers["authorization"])
        assertNull(request.headers["x-api-key"])
    }

    @ParameterizedTest
    @CsvSource("'', jeton", "https://jeeves.test, ''")
    fun `the API key answers while Jeeves is not fully set up`(url: String, token: String) = runTest {
        transport.onStream("/v1/messages", answer)

        client(apiKey = "sk-test", jeeves = JeevesConfig(url, token)).complete(hello) {}

        val request = transport.requests.single()
        assertEquals("https://api.anthropic.com/v1/messages", request.url)
        assertEquals("sk-test", request.headers["x-api-key"])
    }

    @Test
    fun `the API key answers at once when Jeeves cannot be reached`() = runTest {
        transport
            .onStreamFailure("jeeves.test/v1/messages", IOException("Unable to resolve host"))
            .onStream("api.anthropic.com/v1/messages", answer)

        val response = client(apiKey = "sk-test").complete(hello) {}

        assertEquals("ok", response.text)
        assertEquals("sk-test", transport.requests.last().headers["x-api-key"])
        assertEquals(emptyList(), waits)
    }

    @ParameterizedTest
    @CsvSource("502", "503", "529")
    fun `the API key answers when Jeeves is out of order`(status: Int) = runTest {
        transport
            .onStreamFailure("jeeves.test/v1/messages", HttpException(status, "<html>Bad Gateway</html>"))
            .onStream("api.anthropic.com/v1/messages", answer)

        assertEquals("ok", client(apiKey = "sk-test").complete(hello) {}.text)
    }

    @Test
    fun `the API key answers when Jeeves stays silent`() = runTest {
        transport
            .onStreamFailure("jeeves.test/v1/messages", SocketTimeoutException("timeout"))
            .onStream("api.anthropic.com/v1/messages", answer)

        assertEquals("ok", client(apiKey = "sk-test").complete(hello) {}.text)
    }

    @Test
    fun `a failure of the API key after Jeeves is told as the API's`() = runTest {
        transport
            .onStreamFailure("jeeves.test/v1/messages", IOException("Unable to resolve host"))
            .onStreamFailure("api.anthropic.com/v1/messages", jeevesError(401, "authentication_error"))

        val error = assertFailsWith<LlmException> { client(apiKey = "sk-test").complete(hello) {} }

        assertEquals("La clé API Anthropic est refusée. Vérifie-la dans les réglages.", error.message)
    }

    @Test
    fun `an answer Jeeves has started is not started again with the API key`() = runTest {
        transport
            .onStreamFailure("jeeves.test/v1/messages", IOException("Connection reset"), lines = answer.take(2))
            .onStream("api.anthropic.com/v1/messages", answer)
        val heard = mutableListOf<String>()

        assertFailsWith<LlmException> { client(apiKey = "sk-test").complete(hello) { heard += it } }

        assertEquals(listOf("ok"), heard)
        assertEquals(1, transport.requests.size)
    }

    @Test
    fun `a request Jeeves refuses is not sent to the API key`() = runTest {
        transport
            .onStreamFailure("jeeves.test/v1/messages", jeevesError(401, "authentication_error"))
            .onStream("api.anthropic.com/v1/messages", answer)

        val error = assertFailsWith<LlmException> { client(apiKey = "sk-test").complete(hello) {} }

        assertEquals(1, transport.requests.size)
        assertEquals("Jeeves refuse le jeton. Vérifie-le dans les réglages.", error.message)
    }

    @Test
    fun `without an API key, Jeeves being away is tried again then named with what to check`() = runTest {
        transport.onStreamFailure("/v1/messages", IOException("Unable to resolve host"))

        val error = assertFailsWith<LlmException> { client().complete(hello) {} }

        assertEquals(3, transport.requests.size)
        assertEquals("Jeeves est injoignable. Vérifie que Tailscale est actif, puis réessaie.", error.message)
    }

    @Test
    fun `the usage limit of the subscription is not tried again and says when it resets`() = runTest {
        transport.onStreamFailure(
            "/v1/messages",
            jeevesError(
                429,
                "rate_limit_error",
                code = "usage_limit_reached",
                headers = mapOf("retry-after" to "9000", "x-should-retry" to "false"),
            ),
        )

        val error = assertFailsWith<LlmException> { client(apiKey = "sk-test").complete(hello) {} }

        assertEquals(1, transport.requests.size)
        assertEquals(
            "La limite d'utilisation de ton abonnement Claude est atteinte. Réessaie dans environ 3 heures.",
            error.message,
        )
    }

    @Test
    fun `an expired login of Claude Code is told apart from a refused token`() = runTest {
        transport.onStreamFailure(
            "/v1/messages",
            jeevesError(401, "authentication_error", code = "claude_login_required", headers = mapOf("x-should-retry" to "false")),
        )

        val error = assertFailsWith<LlmException> { client().complete(hello) {} }

        assertTrue(error.message!!.startsWith("Claude Code n'est plus connecté à ton compte Claude sur Jeeves."), error.message)
        assertTrue(error.detail!!.startsWith("Jeeves HTTP 401"), error.detail)
    }

    @Test
    fun `an address where something else answers is told as a wrong address, not a wrong model`() = runTest {
        transport.onStreamFailure("/v1/messages", HttpException(404, "404 page not found"))

        val error = assertFailsWith<LlmException> { client().complete(hello) {} }

        assertEquals("Rien ne répond à cette adresse Jeeves. Vérifie-la dans les réglages.", error.message)
    }

    @Test
    fun `a model Claude Code does not know is told as a wrong model`() = runTest {
        transport.onStreamFailure("/v1/messages", jeevesError(404, "not_found_error"))

        val error = assertFailsWith<LlmException> { client().complete(hello) {} }

        assertEquals("Le modèle choisi est introuvable. Corrige son nom dans les réglages.", error.message)
    }
}
