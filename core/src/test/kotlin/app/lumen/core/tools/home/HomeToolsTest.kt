package app.lumen.core.tools.home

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

class HomeToolsTest {
    private val states = """
        [
          {"entity_id":"light.salon","state":"on","attributes":{"friendly_name":"Lumière Salon"}},
          {"entity_id":"light.cuisine","state":"off","attributes":{"friendly_name":"Cuisine"}},
          {"entity_id":"switch.salon_tv","state":"on","attributes":{"friendly_name":"Prise TV salon"}}
        ]
    """.trimIndent()

    private val transport = FakeHttpTransport()
        .on("GET", "/api/states", body = states)
        .on("POST", "/api/services/light/turn_off", body = "[]")
        .on(
            "POST",
            "/api/conversation/process",
            body = """{"response":{"response_type":"action_done","speech":{"plain":{"speech":"Lumière éteinte"}}}}""",
        )
    private val client = HomeAssistantClient(transport) { HomeAssistantConfig("http://ha.local:8123/", "tok") }

    private fun input(vararg pairs: Pair<String, String>) =
        JsonObject(pairs.associate { it.first to JsonPrimitive(it.second) })

    @Test
    fun `assist forwards text and language, returns spoken answer`() = runTest {
        val out = HomeAssistTool(client) { "fr" }.execute(input("text" to "éteins le salon"))

        val req = transport.requests.single()
        assertEquals("http://ha.local:8123/api/conversation/process", req.url)
        assertEquals("Bearer tok", req.headers["Authorization"])
        val body = parseObject(req.body!!)
        assertEquals("fr", body["language"]!!.jsonPrimitive.content)
        assertEquals("[action_done] Lumière éteinte", out.content)
    }

    @Test
    fun `list entities fuzzy-matches names without accents`() = runTest {
        val out = HomeListEntitiesTool(client).execute(input("query" to "lumiere salon"))
        assertTrue(out.content.lines().first().startsWith("light.salon"))
        assertTrue(out.content.lines().none { it.startsWith("light.cuisine") })
    }

    @Test
    fun `list entities filters by domain`() = runTest {
        val out = HomeListEntitiesTool(client).execute(input("domain" to "light"))
        assertEquals(2, out.content.lines().size)
    }

    @Test
    fun `call service merges entity_id into data`() = runTest {
        HomeCallServiceTool(client).execute(
            input("domain" to "light", "service" to "turn_off", "entity_id" to "light.salon"),
        )
        val body = parseObject(transport.requests.single().body!!)
        assertEquals("light.salon", body["entity_id"]!!.jsonPrimitive.content)
    }

    @Test
    fun `unconfigured client fails fast`() = runTest {
        val unconfigured = HomeAssistantClient(transport) { HomeAssistantConfig("", "") }
        assertFailsWith<IllegalArgumentException> { unconfigured.states() }
        assertTrue(transport.requests.isEmpty())
    }
}
