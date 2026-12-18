package app.lumen.core.tools.home

import app.lumen.core.agent.Sensitivity
import app.lumen.core.http.HttpException
import app.lumen.core.json.parseObject
import app.lumen.core.testing.FakeHttpTransport
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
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

    @ParameterizedTest
    @CsvSource(
        "light, turn_off",
        "switch, toggle",
        "cover, open_cover",
        "climate, set_temperature",
        "media_player, media_pause",
        "scene, turn_on",
    )
    fun `everyday devices are driven without confirmation`(domain: String, service: String) {
        val request = input("domain" to domain, "service" to service, "entity_id" to "$domain.salon")
        assertEquals(Sensitivity.SAFE, HomeCallServiceTool(client).sensitivity(request))
    }

    @ParameterizedTest
    @CsvSource(
        "lock, unlock",
        "alarm_control_panel, alarm_disarm",
        "notify, mobile_app_pixel",
        "script, turn_on",
        "automation, trigger",
        "homeassistant, turn_off",
        "homeassistant, restart",
        "shell_command, backup",
        "hassio, host_shutdown",
        "LOCK, unlock",
        "light/../lock, unlock",
        "light, turn_on/../../lock/unlock",
    )
    fun `unlocking, disarming, notifying or anything unknown asks first`(domain: String, service: String) {
        val request = input("domain" to domain, "service" to service, "entity_id" to "lock.entree")
        assertEquals(Sensitivity.CONFIRM, HomeCallServiceTool(client).sensitivity(request))
    }

    @Test
    fun `a call without a domain asks first`() {
        assertEquals(Sensitivity.CONFIRM, HomeCallServiceTool(client).sensitivity(input("service" to "turn_on")))
    }

    @ParameterizedTest
    @CsvSource(
        "light, turn_on/../../lock/unlock",
        "light/../lock, unlock",
        "light, turn_on?x=1",
        "light, 'turn on'",
    )
    fun `a service name cannot reach another service than the one confirmed`(domain: String, service: String) = runTest {
        assertFailsWith<IllegalArgumentException> {
            HomeCallServiceTool(client).execute(input("domain" to domain, "service" to service, "entity_id" to "lock.entree"))
        }
        assertTrue(transport.requests.isEmpty())
    }

    @Test
    fun `call service sends the extra data with the target`() = runTest {
        transport.on("POST", "/api/services/climate/set_temperature", body = "[]")
        HomeCallServiceTool(client).execute(
            buildJsonObject {
                put("domain", "climate")
                put("service", "set_temperature")
                put("entity_id", "climate.salon")
                putJsonObject("data") { put("temperature", 20) }
            },
        )
        val body = parseObject(transport.requests.single().body!!)
        assertEquals(20, body["temperature"]!!.jsonPrimitive.int)
        assertEquals("climate.salon", body["entity_id"]!!.jsonPrimitive.content)
    }

    @Test
    fun `a refusal from home assistant is not reported as done`() = runTest {
        transport.on("POST", "/api/services/light/turn_on", 401, "401: Unauthorized")
        val error = assertFailsWith<HttpException> {
            HomeCallServiceTool(client).execute(input("domain" to "light", "service" to "turn_on"))
        }
        assertEquals(401, error.code)
    }

    @Test
    fun `list entities accepts the domain however it is written`() = runTest {
        val out = HomeListEntitiesTool(client).execute(input("domain" to "Light"))
        assertEquals(2, out.content.lines().size)
    }

    @Test
    fun `list entities understands a request with articles and another word order`() = runTest {
        val out = HomeListEntitiesTool(client).execute(input("query" to "la prise de la tv"))
        assertTrue(out.content.lines().first().startsWith("switch.salon_tv"), out.content)
    }

    @Test
    fun `list entities says so when nothing matches`() = runTest {
        val out = HomeListEntitiesTool(client).execute(input("query" to "piscine"))
        assertFalse(out.content.contains("|"))
    }

    @Test
    fun `a house too big to list says how much is hidden and how to narrow down`() = runTest {
        val sensors = (1..120).joinToString(",") { """{"entity_id":"sensor.temp_$it","state":"20"}""" }
        val big = FakeHttpTransport().on(
            "GET",
            "/api/states",
            body = """[$sensors,{"entity_id":"light.salon","state":"on","attributes":{"friendly_name":"Lumière Salon"}}]""",
        )
        val out = HomeListEntitiesTool(HomeAssistantClient(big) { HomeAssistantConfig("http://ha.local:8123", "tok") })
            .execute(input())

        val listed = out.content.lines().count { it.contains(" | ") }
        assertTrue(listed in 1..60, "listed $listed")
        assertTrue(out.content.contains((121 - listed).toString()), out.content.takeLast(300))
        assertTrue(out.content.contains("light"), out.content.takeLast(300))
    }
}
