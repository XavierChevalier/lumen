package app.lumen.core.tools.web

import app.lumen.core.agent.AssistantTool
import app.lumen.core.agent.ToolOutput
import app.lumen.core.http.HttpRequest
import app.lumen.core.http.HttpTransport
import app.lumen.core.http.requireSuccess
import app.lumen.core.json.asArrayOrEmpty
import app.lumen.core.json.asObjectOrNull
import app.lumen.core.json.objectSchema
import app.lumen.core.json.parseObject
import app.lumen.core.json.requireString
import app.lumen.core.json.stringOrNull
import app.lumen.core.json.stringValue
import app.lumen.core.llm.ToolSpec
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

data class PerplexityConfig(val apiKey: String, val model: String = "sonar")

/** Real-time web answers through Perplexity's OpenAI-compatible API. Claude orchestrates, Perplexity searches. */
class WebSearchTool(
    private val transport: HttpTransport,
    private val config: () -> PerplexityConfig,
) : AssistantTool {
    override val spec = ToolSpec(
        "web_search",
        "Search the live web (news, weather, opening hours, prices, sports, anything after your knowledge " +
            "cutoff). Returns a sourced answer.",
        objectSchema { string("query", "Self-contained question, with location/date if relevant", required = true) },
    )

    override fun describe(input: JsonObject) = "Recherche · ${input.stringOrNull("query")}"

    override suspend fun execute(input: JsonObject): ToolOutput {
        val cfg = config()
        require(cfg.apiKey.isNotBlank()) { "Clé Perplexity manquante." }
        val response = transport.execute(
            HttpRequest(
                method = "POST",
                url = "https://api.perplexity.ai/chat/completions",
                headers = mapOf("Authorization" to "Bearer ${cfg.apiKey}", "Content-Type" to "application/json"),
                body = buildJsonObject {
                    put("model", cfg.model)
                    putJsonArray("messages") {
                        addJsonObject {
                            put("role", "system")
                            put("content", "Be concise and factual. Answer in the language of the question.")
                        }
                        addJsonObject {
                            put("role", "user")
                            put("content", input.requireString("query"))
                        }
                    }
                }.toString(),
            ),
        ).requireSuccess()
        val json = parseObject(response.body)
        val answer = json["choices"].asArrayOrEmpty().firstOrNull().asObjectOrNull()
            ?.get("message").asObjectOrNull()?.get("content").stringValue()
        if (answer.isNullOrBlank()) return ToolOutput.error("The web search returned no answer.")
        val sources = json["citations"].asArrayOrEmpty().mapNotNull { it.stringValue() }.take(5)
        return ToolOutput.ok(
            buildString {
                append(answer)
                if (sources.isNotEmpty()) append("\n\nSources: ").append(sources.joinToString(" "))
            },
        )
    }
}
