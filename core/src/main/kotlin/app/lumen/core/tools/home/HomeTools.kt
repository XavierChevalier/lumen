package app.lumen.core.tools.home

import app.lumen.core.agent.AssistantTool
import app.lumen.core.agent.Sensitivity
import app.lumen.core.agent.ToolOutput
import app.lumen.core.json.objectOrNull
import app.lumen.core.json.objectSchema
import app.lumen.core.json.requireString
import app.lumen.core.json.stringOrNull
import app.lumen.core.llm.ToolSpec
import app.lumen.core.text.TextMatching
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

class HomeAssistTool(
    private val client: HomeAssistantClient,
    private val language: () -> String,
) : AssistantTool {
    override val spec = ToolSpec(
        name = "home_assist",
        description = "Preferred way to control the smart home. Forwards a natural-language command to " +
            "Home Assistant's built-in Assist (e.g. 'éteins la lumière du salon', 'mets le chauffage à 20'). " +
            "Rephrase the user's request as a short, explicit command. If the result is an error or " +
            "'no intent matched', fall back to home_list_entities + home_call_service.",
        inputSchema = objectSchema { string("text", "Command in the user's language", required = true) },
    )

    override fun describe(input: JsonObject) = "Maison · ${input.stringOrNull("text") ?: ""}"

    override suspend fun execute(input: JsonObject) =
        ToolOutput.ok(client.converse(input.requireString("text"), language()))
}

class HomeListEntitiesTool(private val client: HomeAssistantClient) : AssistantTool {
    override val spec = ToolSpec(
        name = "home_list_entities",
        description = "Search Home Assistant entities by name and/or domain (light, switch, climate, cover, " +
            "media_player, scene, script, sensor…). Returns 'entity_id | name | state' lines.",
        inputSchema = objectSchema {
            string("query", "Fuzzy name filter, e.g. 'salon'")
            string("domain", "Restrict to a domain, e.g. 'light'")
        },
    )

    override fun describe(input: JsonObject) = "Maison · recherche ${input.stringOrNull("query") ?: "appareils"}"

    override suspend fun execute(input: JsonObject): ToolOutput {
        val domain = input.stringOrNull("domain")?.lowercase()
        val query = input.stringOrNull("query")
        val candidates = client.states().filter { domain == null || it.domain == domain }
        val matches = if (query == null) candidates else
            TextMatching.best(query, candidates, threshold = 0.45) { listOf(it.name, it.entityId) }
        if (matches.isEmpty()) return ToolOutput.ok("No matching entity.")
        val hidden = matches.size - MAX_RESULTS
        return ToolOutput.ok(
            matches.take(MAX_RESULTS).joinToString("\n") { "${it.entityId} | ${it.name} | ${it.state}" } +
                if (hidden > 0) "\n… $hidden more not shown. Narrow with query or domain: ${byDomain(matches)}" else "",
        )
    }

    private fun byDomain(entities: List<HaEntity>) =
        entities.groupingBy { it.domain }.eachCount().entries.sortedByDescending { it.value }
            .joinToString { "${it.key} (${it.value})" }

    private companion object {
        const val MAX_RESULTS = 40
    }
}

class HomeCallServiceTool(private val client: HomeAssistantClient) : AssistantTool {
    override val spec = ToolSpec(
        name = "home_call_service",
        description = "Call a Home Assistant service, e.g. domain=light service=turn_off " +
            "entity_id=light.salon, or climate.set_temperature with data {\"temperature\": 20}.",
        inputSchema = objectSchema {
            string("domain", "Service domain", required = true)
            string("service", "Service name", required = true)
            string("entity_id", "Target entity id (comma-separated for several)")
            freeObject("data", "Extra service data")
        },
    )

    /**
     * The REST API reaches every entity, also those kept away from voice assistants (locks, alarm):
     * only everyday devices, a slip of which is undone by saying the opposite, go without asking.
     */
    override fun sensitivity(input: JsonObject): Sensitivity {
        val everyday = input.stringOrNull("domain") in EVERYDAY_DOMAINS &&
            input.stringOrNull("service")?.let(HomeAssistantClient::isServiceId) == true
        return if (everyday) Sensitivity.SAFE else Sensitivity.CONFIRM
    }

    override fun describe(input: JsonObject) =
        "Maison · ${input.stringOrNull("service") ?: ""} ${input.stringOrNull("entity_id") ?: ""}".trim()

    override suspend fun execute(input: JsonObject): ToolOutput {
        val data = buildMap {
            putAll(input.objectOrNull("data") ?: emptyMap())
            input.stringOrNull("entity_id")?.let { put("entity_id", JsonPrimitive(it)) }
        }
        val raw = client.callService(input.requireString("domain"), input.requireString("service"), JsonObject(data))
        return ToolOutput.ok("OK. Changed states: ${raw.take(800)}")
    }

    private companion object {
        val EVERYDAY_DOMAINS = setOf(
            "light", "switch", "fan", "cover", "climate", "media_player", "humidifier", "vacuum", "water_heater",
            "scene", "input_boolean",
        )
    }
}
