package app.lumen.core.tools.code

import app.lumen.core.agent.AssistantTool
import app.lumen.core.http.HttpRequest
import app.lumen.core.http.HttpResponse
import app.lumen.core.http.HttpTransport
import app.lumen.core.jeeves.JeevesConfig
import app.lumen.core.json.ToolInputException
import app.lumen.core.json.parseObject
import app.lumen.core.testing.FakeHttpTransport
import app.lumen.core.tools.github.GitHubClient
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ClaudeCodeToolsTest {
    private val transport = FakeHttpTransport()
    private val github = GitHubClient(transport, { "ghp_x" })
    private val jeeves = JeevesTasks(transport) { JeevesConfig("https://jeeves.test/", "jeton") }
    private val darkMode = input("repo" to "x/r", "instruction" to "Ajoute un mode sombre", "issue_number" to "#12")

    private fun input(vararg pairs: Pair<String, String>) =
        JsonObject(pairs.associate { it.first to JsonPrimitive(it.second) })

    private fun List<AssistantTool>.named(name: String) = single { it.spec.name == name }

    @Test
    fun `a task goes to Jeeves when it is set up, GitHub token or not`() = runTest {
        transport.on("POST", "/v1/tasks", 202, """{"id":"20261219-101500-0123abcd","status":"queued"}""")

        val out = claudeCodeTools(jeeves, github).named("claude_code_task").execute(darkMode)

        val request = transport.requests.single()
        assertEquals("https://jeeves.test/v1/tasks", request.url)
        assertEquals("Bearer jeton", request.headers["Authorization"])
        val body = parseObject(request.body!!)
        assertEquals("x/r", body["repo"]!!.jsonPrimitive.content)
        assertEquals("Ajoute un mode sombre", body["instruction"]!!.jsonPrimitive.content)
        assertEquals("12", body["issue_number"]!!.jsonPrimitive.content)
        assertTrue(out.content.contains("20261219-101500-0123abcd"), out.content)
    }

    @Test
    fun `without Jeeves a task goes to the Claude Code GitHub Action of the repository`() = runTest {
        transport.on("POST", "repos/x/r/issues/12/comments", 201, """{"html_url":"https://github.com/x/r/issues/12"}""")

        val tools = claudeCodeTools(jeeves = null, github = github)
        val out = tools.single().execute(darkMode)

        assertTrue(parseObject(transport.requests.single().body!!)["body"]!!.jsonPrimitive.content.startsWith("@claude "))
        assertTrue(out.content.contains("https://github.com/x/r/issues/12"), out.content)
    }

    @Test
    fun `with neither Jeeves nor a GitHub token there is no code task to offer`() {
        assertEquals(emptyList(), claudeCodeTools(jeeves = null, github = null))
    }

    @Test
    fun `a repository Jeeves cannot work on is refused with the reason it gave`() = runTest {
        transport.on(
            "POST",
            "/v1/tasks",
            400,
            """{"type":"error","error":{"type":"invalid_request_error","message":"no way to work on x/r from Jeeves: no clone"}}""",
        )

        val error = assertFailsWith<JeevesException> { ClaudeCodeTaskTool(jeeves).execute(darkMode) }

        assertTrue(error.message!!.contains("no way to work on x/r from Jeeves: no clone"), error.message)
    }

    @Test
    fun `a token Jeeves refuses is named as what to fix`() = runTest {
        transport.on("POST", "/v1/tasks", 401, """{"type":"error","error":{"type":"authentication_error","message":"invalid token"}}""")

        val error = assertFailsWith<JeevesException> { ClaudeCodeTaskTool(jeeves).execute(darkMode) }

        assertTrue(error.message!!.contains("token"), error.message)
    }

    @Test
    fun `an address that is not Jeeves is named as what to fix`() = runTest {
        transport.on("POST", "/v1/tasks", 200, "<html>Welcome</html>")

        val error = assertFailsWith<JeevesException> { ClaudeCodeTaskTool(jeeves).execute(darkMode) }

        assertTrue(error.message!!.contains("URL"), error.message)
    }

    @Test
    fun `Jeeves being away is told with what to turn on`() = runTest {
        val offline = object : HttpTransport {
            override suspend fun execute(request: HttpRequest): HttpResponse = throw IOException("Unable to resolve host")

            override suspend fun stream(request: HttpRequest, onLine: suspend (String) -> Unit) = Unit
        }
        val away = JeevesTasks(offline) { JeevesConfig("https://jeeves.test", "jeton") }

        val error = assertFailsWith<JeevesException> { ClaudeCodeTaskTool(away).execute(darkMode) }

        assertTrue(error.message!!.contains("Tailscale"), error.message)
    }

    @Test
    fun `asking how it went tells the latest tasks, each with how it ended`() = runTest {
        transport.on(
            "GET",
            "/v1/tasks",
            body = """{"tasks":[
                {"id":"t3","repo":"x/r","status":"running"},
                {"id":"t2","repo":"x/web","status":"done","result":"PR: https://github.com/x/web/pull/7 - Dark mode","is_error":false},
                {"id":"t1","repo":"x/api","status":"done","result":"NONE: the tests fail on main","is_error":true}
            ]}""",
        )

        val out = ClaudeCodeTaskStatusTool(jeeves).execute(JsonObject(emptyMap()))

        assertEquals(
            listOf(
                "t3 · x/r · running",
                "t2 · x/web · done: PR: https://github.com/x/web/pull/7 - Dark mode",
                "t1 · x/api · failed: NONE: the tests fail on main",
            ),
            out.content.lines(),
        )
    }

    @Test
    fun `asking about one task tells that one`() = runTest {
        transport.on("GET", "/v1/tasks/20261219-101500-0123abcd", body = """{"id":"20261219-101500-0123abcd","repo":"x/r","status":"queued"}""")

        val out = ClaudeCodeTaskStatusTool(jeeves).execute(input("task_id" to "20261219-101500-0123abcd"))

        assertEquals("20261219-101500-0123abcd · x/r · waiting for its turn", out.content)
    }

    @Test
    fun `something that is not a task id is refused before Jeeves is asked`() = runTest {
        assertFailsWith<ToolInputException> {
            ClaudeCodeTaskStatusTool(jeeves).execute(input("task_id" to "../messages"))
        }
        assertTrue(transport.requests.isEmpty())
    }

    @Test
    fun `nothing handed over yet is said, not left blank`() = runTest {
        transport.on("GET", "/v1/tasks", body = """{"tasks":[]}""")

        val out = ClaudeCodeTaskStatusTool(jeeves).execute(JsonObject(emptyMap()))

        assertEquals("No task has been handed to Jeeves yet.", out.content)
    }
}
