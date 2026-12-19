package app.lumen.core.tools.github

import app.lumen.core.agent.Sensitivity
import app.lumen.core.http.HttpException
import app.lumen.core.json.parseObject
import app.lumen.core.testing.FakeHttpTransport
import app.lumen.core.tools.code.ClaudeCodeTaskTool
import app.lumen.core.tools.code.GitHubActionRunner
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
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
            "github.com/xavier/lumen",
            "https://github.com/xavier/lumen/tree/main",
            "https://github.com/xavier/lumen/issues/12",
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
        ClaudeCodeTaskTool(GitHubActionRunner(gh)).execute(input("repo" to "x/r", "instruction" to "Ajoute un dark mode"))
        val body = parseObject(transport.requests.single().body!!)
        assertTrue(body["body"]!!.jsonPrimitive.content.startsWith("@claude Ajoute un dark mode"))
    }

    @Test
    fun `claude code task comments on existing issue when number given`() = runTest {
        transport.on("POST", "repos/x/r/issues/12/comments", 201, """{"html_url":"u"}""")
        ClaudeCodeTaskTool(GitHubActionRunner(gh)).execute(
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

    @Test
    fun `a repo given without its owner is refused before any request`() = runTest {
        assertFailsWith<IllegalArgumentException> { CreateBranchTool(gh).execute(input("repo" to "lumen", "branch" to "feat")) }
        assertTrue(transport.requests.isEmpty())
    }

    @Test
    fun `a missing token is reported before any request`() = runTest {
        val error = assertFailsWith<IllegalArgumentException> {
            ListReposTool(GitHubClient(transport, { " " })).execute(input())
        }
        assertTrue(error.message!!.contains("Token GitHub"))
        assertTrue(transport.requests.isEmpty())
    }

    @Test
    fun `create branch says which source branch does not exist`() = runTest {
        transport.on("GET", "repos/x/r/git/ref/heads/nope", 404, """{"message":"Not Found"}""")
        val out = CreateBranchTool(gh).execute(input("repo" to "x/r", "branch" to "feat", "from" to "nope"))
        assertTrue(out.isError)
        assertTrue(out.content.contains("'nope'"), out.content)
        assertTrue(transport.requests.none { it.method == "POST" })
    }

    @Test
    fun `pull request targets the default branch when none is given`() = runTest {
        transport
            .on("GET", "repos/x/r", body = """{"default_branch":"develop"}""")
            .on("POST", "repos/x/r/pulls", 201, """{"number":8,"html_url":"https://github.com/x/r/pull/8"}""")
        CreatePullRequestTool(gh).execute(input("repo" to "x/r", "title" to "Feat", "head" to "feat"))
        assertEquals("develop", parseObject(transport.requests.last().body!!)["base"]!!.jsonPrimitive.content)
    }

    @Test
    fun `a refusal from github keeps the reason github gave`() = runTest {
        transport.on(
            "POST",
            "repos/x/r/pulls",
            422,
            """{"message":"Validation Failed","errors":[{"message":"A pull request already exists for x:feat."}]}""",
        )
        val error = assertFailsWith<HttpException> {
            CreatePullRequestTool(gh).execute(input("repo" to "x/r", "title" to "Feat", "head" to "feat", "base" to "main"))
        }
        assertEquals(422, error.code)
        assertTrue(error.message!!.contains("A pull request already exists"))
    }

    @ParameterizedTest
    @CsvSource("true, privé", "false, public")
    fun `the repo created has the visibility the confirmation announced`(private: Boolean, announced: String) = runTest {
        transport.on("POST", "user/repos", 201, """{"full_name":"x/lumen-web","html_url":"https://github.com/x/lumen-web"}""")
        val tool = CreateRepoTool(gh)
        val request = JsonObject(mapOf("name" to JsonPrimitive("lumen-web"), "private" to JsonPrimitive(private)))

        val out = tool.execute(request)

        assertTrue(tool.describe(request).contains(announced))
        assertEquals(private, parseObject(transport.requests.single().body!!)["private"]!!.jsonPrimitive.boolean)
        assertTrue(out.content.contains("https://github.com/x/lumen-web"))
    }

    @Test
    fun `a repo is private unless asked otherwise`() = runTest {
        transport.on("POST", "user/repos", 201, """{"full_name":"x/lumen-web"}""")
        CreateRepoTool(gh).execute(input("name" to "lumen-web"))
        assertTrue(parseObject(transport.requests.single().body!!)["private"]!!.jsonPrimitive.boolean)
    }

    @ParameterizedTest
    @ValueSource(strings = ["12", "#12", " 12 "])
    fun `claude code task understands an issue number however it is written`(number: String) = runTest {
        transport.on("POST", "repos/x/r/issues/12/comments", 201, """{"html_url":"u"}""")
        val tool = ClaudeCodeTaskTool(GitHubActionRunner(gh))
        val request = input("repo" to "x/r", "instruction" to "fix", "issue_number" to number)

        tool.execute(request)

        assertEquals("https://api.github.com/repos/x/r/issues/12/comments", transport.requests.single().url)
        assertTrue(tool.describe(request).contains("#12"), tool.describe(request))
    }

    @Test
    fun `claude code task refuses an issue number that is not a number rather than opening a new issue`() = runTest {
        assertFailsWith<IllegalArgumentException> {
            ClaudeCodeTaskTool(GitHubActionRunner(gh)).execute(input("repo" to "x/r", "instruction" to "fix", "issue_number" to "la dernière"))
        }
        assertTrue(transport.requests.isEmpty())
    }

    @Test
    fun `claude code task titles the issue with the start of the instruction`() = runTest {
        transport.on("POST", "repos/x/r/issues", 201, """{"html_url":"https://github.com/x/r/issues/1"}""")
        val out = ClaudeCodeTaskTool(GitHubActionRunner(gh)).execute(input("repo" to "x/r", "instruction" to "Ajoute un dark mode"))
        assertEquals("Ajoute un dark mode", parseObject(transport.requests.single().body!!)["title"]!!.jsonPrimitive.content)
        assertTrue(out.content.contains("https://github.com/x/r/issues/1"))
    }

    @ParameterizedTest
    @ValueSource(strings = ["post", "Delete", " patch ", "PUT", "HEAD", "GET /user", "GETS"])
    fun `generic api confirms everything that is not a plain read`(method: String) {
        assertEquals(Sensitivity.CONFIRM, GitHubApiTool(gh).sensitivity(input("method" to method, "path" to "repos/x/r")))
    }

    @Test
    fun `generic api confirms a call without a usable method`() {
        val tool = GitHubApiTool(gh)
        assertEquals(Sensitivity.CONFIRM, tool.sensitivity(input("path" to "repos/x/r")))
        assertEquals(
            Sensitivity.CONFIRM,
            tool.sensitivity(JsonObject(mapOf("method" to JsonObject(mapOf("GET" to JsonPrimitive("GET")))))),
        )
    }

    @Test
    fun `generic api sends the method it asked confirmation for`() = runTest {
        transport.on("DELETE", "repos/x/r/git/refs/heads/old", 204, "")
        val tool = GitHubApiTool(gh)
        val request = input("method" to "delete", "path" to "/repos/x/r/git/refs/heads/old")

        assertEquals(Sensitivity.CONFIRM, tool.sensitivity(request))
        val out = tool.execute(request)

        assertEquals("DELETE", transport.requests.single().method)
        assertTrue(out.content.startsWith("HTTP 204"))
    }

    @Test
    fun `a read written in lowercase with a stray body is a plain GET`() = runTest {
        transport.on("GET", "repos/x/r", body = """{"full_name":"x/r"}""")
        val tool = GitHubApiTool(gh)
        val request = JsonObject(
            mapOf("method" to JsonPrimitive("get"), "path" to JsonPrimitive("repos/x/r"), "body" to JsonObject(emptyMap())),
        )

        assertEquals(Sensitivity.SAFE, tool.sensitivity(request))
        tool.execute(request)

        assertEquals("GET", transport.requests.single().method)
        assertNull(transport.requests.single().body)
    }

    @Test
    fun `generic api accepts the full api url github gives in its answers`() = runTest {
        transport.on("GET", "repos/x/r/issues/3", body = """{"number":3}""")
        GitHubApiTool(gh).execute(input("method" to "GET", "path" to "https://api.github.com/repos/x/r/issues/3"))
        assertEquals("https://api.github.com/repos/x/r/issues/3", transport.requests.single().url)
    }

    @Test
    fun `list repos without a filter gives every repo with its description`() = runTest {
        transport.on(
            "GET",
            "organization_member",
            body = """[{"full_name":"x/lumen","description":"Assistant Android"},{"full_name":"x/dotfiles","description":null}]""",
        )
        val out = ListReposTool(gh).execute(input())
        assertEquals(2, out.content.lines().size)
        assertTrue(out.content.lines().first().contains("x/lumen") && out.content.lines().first().contains("Assistant Android"))
    }

    /** One issue as `GET /repos/{owner}/{repo}/issues` returns it: mostly links. */
    private fun issueJson(n: Int): String {
        val api = "https://api.github.com/repos/x/r"
        val user = """{"login":"xavier","id":1,"node_id":"MDQ6VXNlcjE=","avatar_url":"https://avatars.githubusercontent.com/u/1?v=4",""" +
            """"gravatar_id":"","url":"https://api.github.com/users/xavier","html_url":"https://github.com/xavier",""" +
            """"followers_url":"https://api.github.com/users/xavier/followers",""" +
            """"following_url":"https://api.github.com/users/xavier/following{/other_user}",""" +
            """"gists_url":"https://api.github.com/users/xavier/gists{/gist_id}",""" +
            """"starred_url":"https://api.github.com/users/xavier/starred{/owner}{/repo}",""" +
            """"subscriptions_url":"https://api.github.com/users/xavier/subscriptions",""" +
            """"organizations_url":"https://api.github.com/users/xavier/orgs","repos_url":"https://api.github.com/users/xavier/repos",""" +
            """"events_url":"https://api.github.com/users/xavier/events{/privacy}",""" +
            """"received_events_url":"https://api.github.com/users/xavier/received_events","type":"User","site_admin":false}"""
        return """{"url":"$api/issues/$n","repository_url":"$api","labels_url":"$api/issues/$n/labels{/name}",""" +
            """"comments_url":"$api/issues/$n/comments","events_url":"$api/issues/$n/events",""" +
            """"html_url":"https://github.com/x/r/issues/$n","id":${3000000000 + n},"node_id":"I_kwDOAbCdEf5${n}abcd",""" +
            """"number":$n,"title":"Issue numéro $n","user":$user,"labels":[],"state":"open","locked":false,""" +
            """"assignee":$user,"assignees":[$user],"milestone":null,"comments":0,"created_at":"2026-12-01T08:00:00Z",""" +
            """"updated_at":"2026-12-02T08:00:00Z","closed_at":null,"author_association":"OWNER","active_lock_reason":null,""" +
            """"body":"Le bouton ne répond pas.","reactions":{"url":"$api/issues/$n/reactions","total_count":0},""" +
            """"timeline_url":"$api/issues/$n/timeline","performed_via_github_app":null,"state_reason":null}"""
    }

    @Test
    fun `a page of issues reaches the model whole`() = runTest {
        transport.on("GET", "repos/x/r/issues?per_page=10", body = (1..10).joinToString(",", "[", "]", transform = ::issueJson))
        val out = GitHubApiTool(gh).execute(input("method" to "GET", "path" to "repos/x/r/issues?per_page=10"))
        (1..10).forEach { n ->
            assertTrue(out.content.contains("Issue numéro $n\""), "issue $n is missing")
            assertTrue(out.content.contains("https://github.com/x/r/issues/$n\""), "link of issue $n is missing")
        }
    }

    @Test
    fun `an answer too long for the model says that it was cut`() = runTest {
        transport.on("GET", "repos/x/r/issues", body = (1..300).joinToString(",", "[", "]", transform = ::issueJson))
        val out = GitHubApiTool(gh).execute(input("method" to "GET", "path" to "repos/x/r/issues"))
        assertTrue(out.content.length < 20_000)
        assertFalse(out.content.contains("Issue numéro 300\""))
        assertTrue(out.content.contains("truncated"), out.content.takeLast(200))
    }
}
