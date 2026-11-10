package app.lumen.core.tools.web

import app.lumen.core.json.parseObject
import app.lumen.core.testing.FakeHttpTransport
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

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
}
