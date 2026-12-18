package app.lumen.core.tools.home

import app.lumen.core.http.HttpRequest
import app.lumen.core.http.HttpTransport
import app.lumen.core.http.requireSuccess
import app.lumen.core.json.LenientJson
import app.lumen.core.json.asObjectOrNull
import app.lumen.core.json.stringValue
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

data class HomeAssistantConfig(val baseUrl: String, val token: String) {
    val isConfigured: Boolean
        get() = baseUrl.isNotBlank() && token.isNotBlank()
}

data class HaEntity(val entityId: String, val name: String, val state: String) {
    val domain: String
        get() = entityId.substringBefore('.')
}

/** Thin REST client. https://developers.home-assistant.io/docs/api/rest */
class HomeAssistantClient(
    private val transport: HttpTransport,
    private val config: () -> HomeAssistantConfig,
) {
    suspend fun states(): List<HaEntity> {
        val body = call("GET", "/api/states").body
        val array = LenientJson.parseToJsonElement(body) as? JsonArray ?: return emptyList()
        return array.mapNotNull { it.asObjectOrNull() }.map { obj ->
            val id = obj["entity_id"].stringValue().orEmpty()
            HaEntity(
                entityId = id,
                name = obj["attributes"].asObjectOrNull()?.get("friendly_name").stringValue() ?: id,
                state = obj["state"].stringValue().orEmpty(),
            )
        }
    }

    suspend fun callService(domain: String, service: String, data: JsonObject): String {
        // Both end up in the path: "turn_on/../../lock/unlock" would call another service than the one named.
        require(isServiceId(domain) && isServiceId(service)) { "Invalid Home Assistant service '$domain.$service'" }
        return call("POST", "/api/services/$domain/$service", data).body
    }

    /** HA's own NLU (Assist): handles aliases, areas, French sentences natively. */
    suspend fun converse(text: String, language: String): String {
        val body = call(
            "POST",
            "/api/conversation/process",
            buildJsonObject {
                put("text", text)
                put("language", language)
            },
        ).body
        val response = LenientJson.parseToJsonElement(body).asObjectOrNull()?.get("response").asObjectOrNull()
        val speech = response?.get("speech").asObjectOrNull()?.get("plain").asObjectOrNull()
            ?.get("speech").stringValue()
        val type = response?.get("response_type").stringValue()
        return listOfNotNull(type?.let { "[$it]" }, speech).joinToString(" ").ifBlank { body.take(500) }
    }

    private suspend fun call(method: String, path: String, body: JsonElement? = null) = config().let { cfg ->
        require(cfg.isConfigured) { "Home Assistant n'est pas configuré (URL + token dans Réglages)." }
        transport.execute(
            HttpRequest(
                method = method,
                url = cfg.baseUrl.trimEnd('/') + path,
                headers = mapOf(
                    "Authorization" to "Bearer ${cfg.token}",
                    "Content-Type" to "application/json",
                ),
                body = body?.toString(),
            ),
        ).requireSuccess()
    }

    companion object {
        private val serviceId = Regex("[a-z0-9_]+")

        /** Domains and services are lowercase slugs ("light", "turn_off"). */
        fun isServiceId(name: String) = serviceId.matches(name)
    }
}
