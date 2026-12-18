package app.lumen.core.tools.web

import app.lumen.core.http.HttpException
import app.lumen.core.json.parseObject
import app.lumen.core.testing.FakeHttpTransport
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class WebSearchToolTest {
    @Test
    fun `returns answer with sources`() = runTest {
        val transport = FakeHttpTransport().on(
            "POST",
            "/chat/completions",
            body = """{"choices":[{"message":{"content":"Il pleut à Grenoble."}}],"citations":["https://a","https://b"]}""",
        )
        val out = WebSearchTool(transport) { PerplexityConfig("pplx") }
            .execute(JsonObject(mapOf("query" to JsonPrimitive("météo Grenoble"))))

        assertEquals("Il pleut à Grenoble.\n\nSources: https://a https://b", out.content)
        assertEquals("sonar", parseObject(transport.requests.single().body!!)["model"]!!.jsonPrimitive.content)
        assertEquals("Bearer pplx", transport.requests.single().headers["Authorization"])
    }

    private fun query(text: String) = JsonObject(mapOf("query" to JsonPrimitive(text)))

    @Test
    fun `a reply without an answer is a failure, not an empty result`() = runTest {
        val transport = FakeHttpTransport().on("POST", "/chat/completions", body = """{"choices":[]}""")
        val out = WebSearchTool(transport) { PerplexityConfig("pplx") }.execute(query("météo Grenoble"))
        assertTrue(out.isError)
    }

    @Test
    fun `an answer without sources is returned as is`() = runTest {
        val transport = FakeHttpTransport()
            .on("POST", "/chat/completions", body = """{"choices":[{"message":{"content":"Il pleut."}}]}""")
        val out = WebSearchTool(transport) { PerplexityConfig("pplx") }.execute(query("météo Grenoble"))
        assertEquals("Il pleut.", out.content)
    }

    @Test
    fun `a missing key is reported before any request`() = runTest {
        val transport = FakeHttpTransport()
        assertFailsWith<IllegalArgumentException> { WebSearchTool(transport) { PerplexityConfig(" ") }.execute(query("x")) }
        assertTrue(transport.requests.isEmpty())
    }

    @Test
    fun `a refusal from perplexity keeps its status`() = runTest {
        val transport = FakeHttpTransport().on("POST", "/chat/completions", 429, """{"error":{"message":"Rate limit"}}""")
        val error = assertFailsWith<HttpException> { WebSearchTool(transport) { PerplexityConfig("pplx") }.execute(query("x")) }
        assertEquals(429, error.code)
    }
}
