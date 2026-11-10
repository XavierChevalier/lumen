package app.lumen.core.tools.github

import app.lumen.core.agent.Sensitivity
import app.lumen.core.json.parseObject
import app.lumen.core.testing.FakeHttpTransport
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class GitHubToolsTest {
    private val transport = FakeHttpTransport()
    private val gh = GitHubClient(transport, { "ghp_x" })

    private fun input(vararg pairs: Pair<String, String>) =
        JsonObject(pairs.associate { it.first to JsonPrimitive(it.second) })

    @ParameterizedTest
    @ValueSource(
        strings = [
            "xavier/lumen",
            "https://github.com/xavier/lumen",
            "https://github.com/xavier/lumen.git",
            "git@github.com:xavier/lumen.git",
            " xavier/lumen/ ",
        ],
    )
    fun `repo references are normalized`(raw: String) {
        assertEquals("xavier/lumen", RepoRef.parse(raw))
    }

    @Test
    fun `create branch resolves default branch then sha then creates ref`() = runTest {
        transport
            .on("GET", "repos/x/r", body = """{"default_branch":"develop"}""")
            .on("GET", "repos/x/r/git/ref/heads/develop", body = """{"object":{"sha":"abc1234def"}}""")
            .on("POST", "repos/x/r/git/refs", 201, """{"ref":"refs/heads/feat"}""")

        val out = CreateBranchTool(gh).execute(input("repo" to "x/r", "branch" to "feat"))

        val post = transport.requests.last()
        assertEquals("https://api.github.com/repos/x/r/git/refs", post.url)
        assertEquals("Bearer ghp_x", post.headers["Authorization"])
        val body = parseObject(post.body!!)
        assertEquals("refs/heads/feat", body["ref"]!!.jsonPrimitive.content)
        assertEquals("abc1234def", body["sha"]!!.jsonPrimitive.content)
        assertTrue(out.content.contains("from 'develop'"))
    }

    @Test
    fun `pull request uses explicit base without extra lookup`() = runTest {
        transport.on("POST", "repos/x/r/pulls", 201, """{"number":7,"html_url":"https://github.com/x/r/pull/7"}""")
        val out = CreatePullRequestTool(gh).execute(
            input("repo" to "x/r", "title" to "Feat", "head" to "feat", "base" to "main"),
        )
        assertEquals(1, transport.requests.size)
        assertTrue(out.content.contains("#7"))
    }

    @Test
    fun `claude code task opens an issue mentioning @claude`() = runTest {
        transport.on("POST", "repos/x/r/issues", 201, """{"html_url":"https://github.com/x/r/issues/1"}""")
        ClaudeCodeTaskTool(gh).execute(input("repo" to "x/r", "instruction" to "Ajoute un dark mode"))
        val body = parseObject(transport.requests.single().body!!)
        assertTrue(body["body"]!!.jsonPrimitive.content.startsWith("@claude Ajoute un dark mode"))
    }

    @Test
    fun `claude code task comments on existing issue when number given`() = runTest {
        transport.on("POST", "repos/x/r/issues/12/comments", 201, """{"html_url":"u"}""")
        ClaudeCodeTaskTool(gh).execute(
            JsonObject(
                mapOf(
                    "repo" to JsonPrimitive("x/r"),
                    "instruction" to JsonPrimitive("fix"),
                    "issue_number" to JsonPrimitive(12),
                ),
            ),
        )
        assertTrue(transport.requests.single().url.endsWith("issues/12/comments"))
    }

    @Test
    fun `generic api only confirms writes`() {
        val tool = GitHubApiTool(gh)
        assertEquals(Sensitivity.SAFE, tool.sensitivity(input("method" to "GET", "path" to "user")))
        assertEquals(Sensitivity.CONFIRM, tool.sensitivity(input("method" to "PUT", "path" to "x")))
    }

    @Test
    fun `list repos fuzzy filters`() = runTest {
        transport.on(
            "GET",
            "organization_member",
            body = """[{"full_name":"x/lumen-assistant"},{"full_name":"x/dotfiles"}]""",
        )
        val out = ListReposTool(gh).execute(input("query" to "lumen"))
        assertEquals("x/lumen-assistant — ", out.content)
    }
}
