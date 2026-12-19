package app.lumen.core.tools.code

import app.lumen.core.http.HttpRequest
import app.lumen.core.http.HttpTransport
import app.lumen.core.jeeves.JeevesConfig
import app.lumen.core.json.LenientJson
import app.lumen.core.json.ToolInputException
import app.lumen.core.json.asArrayOrEmpty
import app.lumen.core.json.asObjectOrNull
import app.lumen.core.json.stringValue
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.IOException

/** What went wrong with Jeeves, in words the model can turn into what to fix. */
class JeevesException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Coding tasks on a Jeeves server (`/v1/tasks` of its Lumen gateway): Claude Code works there in
 * a checkout of the repository, on the owner's Claude subscription, and opens a pull request.
 */
class JeevesTasks(
    private val transport: HttpTransport,
    private val config: () -> JeevesConfig,
) : ClaudeCodeRunner {
    override suspend fun submit(task: CodeTask): String {
        val created = call(
            "POST",
            "/v1/tasks",
            buildJsonObject {
                put("repo", task.repo)
                put("instruction", task.instruction)
                task.title?.let { put("title", it) }
                task.issueNumber?.let { put("issue_number", it) }
            },
        )
        return "Claude Code task ${created["id"].stringValue()} is queued on Jeeves for ${task.repo}. It works on " +
            "its own and opens a pull request when done; claude_code_task_status tells how it went."
    }

    suspend fun status(id: String): String {
        // The id ends up in the path.
        if (!ID.matches(id)) throw ToolInputException("task_id must be an id given by claude_code_task, got '$id'")
        return call("GET", "/v1/tasks/$id").line()
    }

    suspend fun latest(): String =
        call("GET", "/v1/tasks")["tasks"].asArrayOrEmpty()
            .mapNotNull { it.asObjectOrNull()?.line() }
            .joinToString("\n")
            .ifEmpty { "No task has been handed to Jeeves yet." }

    private fun JsonObject.line(): String {
        val outcome = when (val status = this["status"].stringValue()) {
            "done" -> (if (this["is_error"].stringValue() == "true") "failed: " else "done: ") + this["result"].stringValue()
            "queued" -> "waiting for its turn"
            "interrupted" -> "interrupted by a restart of Jeeves, to be asked again"
            else -> status.orEmpty()
        }
        return "${this["id"].stringValue()} · ${this["repo"].stringValue()} · $outcome"
    }

    private suspend fun call(method: String, path: String, body: JsonObject? = null): JsonObject {
        val cfg = config()
        val response = try {
            transport.execute(
                HttpRequest(
                    method = method,
                    url = cfg.baseUrl.trim().trimEnd('/') + path,
                    headers = mapOf("Authorization" to "Bearer ${cfg.token}", "Content-Type" to "application/json"),
                    body = body?.toString(),
                ),
            )
        } catch (e: IOException) {
            // A cancelled call fails with an IOException too: that is not Jeeves being away.
            currentCoroutineContext().ensureActive()
            throw JeevesException("Jeeves cannot be reached: Tailscale must be on (${e.message}).", e)
        }
        val answer = try {
            LenientJson.parseToJsonElement(response.body).asObjectOrNull()
        } catch (_: SerializationException) {
            null
        }
        if (response.isSuccessful && answer != null) return answer
        val reason = answer?.get("error").asObjectOrNull()?.get("message").stringValue()
        throw JeevesException(
            when {
                response.code == 401 -> "Jeeves refuses the token set in the settings."
                reason != null -> "Jeeves refused: $reason"
                else -> "Unexpected answer from Jeeves (HTTP ${response.code}): check its URL in the settings."
            },
        )
    }

    private companion object {
        val ID = Regex("""[\w-]{1,64}""")
    }
}
