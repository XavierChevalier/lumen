package app.lumen.core.tools.github

import app.lumen.core.http.HttpRequest
import app.lumen.core.http.HttpTransport
import app.lumen.core.http.requireSuccess
import app.lumen.core.json.LenientJson
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

class GitHubClient(
    private val transport: HttpTransport,
    private val token: () -> String,
    private val baseUrl: String = "https://api.github.com",
) {
    suspend fun get(path: String): JsonElement = parse(raw("GET", path).body)

    suspend fun post(path: String, body: JsonObject): JsonObject = parse(raw("POST", path, body.toString()).body).jsonObject

    suspend fun raw(method: String, path: String, body: String? = null) = token().let { t ->
        require(t.isNotBlank()) { "Token GitHub manquant (Réglages)." }
        transport.execute(
            HttpRequest(
                method = method.uppercase(),
                url = baseUrl + "/" + path.trimStart('/'),
                headers = mapOf(
                    "Authorization" to "Bearer $t",
                    "Accept" to "application/vnd.github+json",
                    "X-GitHub-Api-Version" to "2022-11-28",
                    "Content-Type" to "application/json",
                ),
                body = body,
            ),
        ).requireSuccess()
    }

    private fun parse(body: String): JsonElement =
        if (body.isBlank()) JsonObject(emptyMap()) else LenientJson.parseToJsonElement(body)
}

/** Accepts "owner/repo", "https://github.com/owner/repo(.git)" or "git@github.com:owner/repo.git". */
object RepoRef {
    private val pattern = Regex("""(?:github\.com[/:])?([\w.-]+)/([\w.-]+?)(?:\.git)?/?$""")

    fun parse(raw: String): String {
        val match = pattern.find(raw.trim()) ?: throw IllegalArgumentException("Repo must be 'owner/name', got '$raw'")
        return "${match.groupValues[1]}/${match.groupValues[2]}"
    }
}
