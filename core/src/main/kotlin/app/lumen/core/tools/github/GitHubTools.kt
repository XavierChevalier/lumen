package app.lumen.core.tools.github

import app.lumen.core.agent.AssistantTool
import app.lumen.core.agent.Sensitivity
import app.lumen.core.agent.ToolOutput
import app.lumen.core.http.HttpException
import app.lumen.core.json.LenientJson
import app.lumen.core.json.ToolInputException
import app.lumen.core.json.asArrayOrEmpty
import app.lumen.core.json.asObjectOrNull
import app.lumen.core.json.booleanOr
import app.lumen.core.json.objectSchema
import app.lumen.core.json.requireString
import app.lumen.core.json.stringOrNull
import app.lumen.core.json.stringValue
import app.lumen.core.llm.ToolSpec
import app.lumen.core.text.TextMatching
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

private fun JsonObject.repo() = RepoRef.parse(requireString("repo"))

private fun JsonObject.url() = this["html_url"].stringValue().orEmpty()

class ListReposTool(private val gh: GitHubClient) : AssistantTool {
    override val spec = ToolSpec(
        "github_list_repos",
        "List the user's GitHub repositories (most recently updated first), optionally fuzzy-filtered. " +
            "Use it to resolve a spoken repo name to 'owner/name'.",
        objectSchema { string("query", "Fuzzy filter on repo name") },
    )

    override fun describe(input: JsonObject) = "GitHub · mes repos"

    override suspend fun execute(input: JsonObject): ToolOutput {
        val repos = gh.get("user/repos?sort=updated&per_page=100&affiliation=owner,collaborator,organization_member")
            .asArrayOrEmpty().mapNotNull { it.asObjectOrNull() }
            .map { it["full_name"].stringValue().orEmpty() to (it["description"].stringValue() ?: "") }
        val filtered = input.stringOrNull("query")
            ?.let { q -> TextMatching.best(q, repos, 0.45) { listOf(it.first.substringAfter('/'), it.first) } }
            ?: repos
        return ToolOutput.ok(filtered.take(30).joinToString("\n") { "${it.first} — ${it.second}" }.ifEmpty { "No repo." })
    }
}

class CreateRepoTool(private val gh: GitHubClient) : AssistantTool {
    override val spec = ToolSpec(
        "github_create_repo",
        "Create a new GitHub repository for the authenticated user (private by default, initialized with a README).",
        objectSchema {
            string("name", "Repository name (kebab-case)", required = true)
            string("description", "Short description")
            boolean("private", "Default true")
        },
    )

    override fun sensitivity(input: JsonObject) = Sensitivity.CONFIRM

    override fun describe(input: JsonObject) =
        "Créer le repo ${input.stringOrNull("name")} (${if (input.booleanOr("private", true)) "privé" else "public"})"

    override suspend fun execute(input: JsonObject): ToolOutput {
        val repo = gh.post(
            "user/repos",
            buildJsonObject {
                put("name", input.requireString("name"))
                input.stringOrNull("description")?.let { put("description", it) }
                put("private", input.booleanOr("private", true))
                put("auto_init", true)
            },
        )
        return ToolOutput.ok("Created ${repo["full_name"].stringValue()} ${repo.url()}")
    }
}

class CreateBranchTool(private val gh: GitHubClient) : AssistantTool {
    override val spec = ToolSpec(
        "github_create_branch",
        "Create a branch in a repository from another branch (defaults to the repo's default branch).",
        objectSchema {
            string("repo", "owner/name", required = true)
            string("branch", "New branch name", required = true)
            string("from", "Source branch (default: repository default branch)")
        },
    )

    override fun sensitivity(input: JsonObject) = Sensitivity.CONFIRM

    override fun describe(input: JsonObject) =
        "Créer la branche ${input.stringOrNull("branch")} sur ${input.stringOrNull("repo")}"

    override suspend fun execute(input: JsonObject): ToolOutput {
        val repo = input.repo()
        val branch = input.requireString("branch")
        val from = input.stringOrNull("from")
            ?: gh.get("repos/$repo").jsonObject["default_branch"].stringValue()
            ?: "main"
        val sha = try {
            gh.get("repos/$repo/git/ref/heads/$from").jsonObject["object"].asObjectOrNull()?.get("sha").stringValue()
        } catch (e: HttpException) {
            if (e.code != 404) throw e
            null
        } ?: return ToolOutput.error("Branch '$from' not found in $repo")
        gh.post(
            "repos/$repo/git/refs",
            buildJsonObject {
                put("ref", "refs/heads/$branch")
                put("sha", sha)
            },
        )
        return ToolOutput.ok("Branch '$branch' created from '$from' (${sha.take(7)}) in $repo")
    }
}

class CreatePullRequestTool(private val gh: GitHubClient) : AssistantTool {
    override val spec = ToolSpec(
        "github_create_pull_request",
        "Open a pull request.",
        objectSchema {
            string("repo", "owner/name", required = true)
            string("title", "PR title", required = true)
            string("head", "Branch containing the changes", required = true)
            string("base", "Target branch (default: repository default branch)")
            string("body", "PR description (markdown)")
            boolean("draft", "Open as draft")
        },
    )

    override fun sensitivity(input: JsonObject) = Sensitivity.CONFIRM

    override fun describe(input: JsonObject) =
        "PR « ${input.stringOrNull("title")} » ${input.stringOrNull("head")} → ${input.stringOrNull("base") ?: "défaut"}"

    override suspend fun execute(input: JsonObject): ToolOutput {
        val repo = input.repo()
        val base = input.stringOrNull("base")
            ?: gh.get("repos/$repo").jsonObject["default_branch"].stringValue()
            ?: "main"
        val pr = gh.post(
            "repos/$repo/pulls",
            buildJsonObject {
                put("title", input.requireString("title"))
                put("head", input.requireString("head"))
                put("base", base)
                input.stringOrNull("body")?.let { put("body", it) }
                put("draft", input.booleanOr("draft", false))
            },
        )
        return ToolOutput.ok("PR #${pr["number"].stringValue()} opened: ${pr.url()}")
    }
}

/**
 * Delegates real coding work to Claude Code running in GitHub Actions
 * (anthropics/claude-code-action reacts to "@claude" mentions in issues/PRs).
 */
class ClaudeCodeTaskTool(private val gh: GitHubClient) : AssistantTool {
    override val spec = ToolSpec(
        "claude_code_task",
        "Ask Claude Code to implement something in a repository (write code, fix a bug, refactor, open a PR). " +
            "Creates an issue mentioning @claude, which triggers the Claude Code GitHub Action installed on the " +
            "repo. Use for any change that requires editing code. Optionally comment on an existing issue/PR instead.",
        objectSchema {
            string("repo", "owner/name", required = true)
            string("instruction", "Detailed instruction for Claude Code", required = true)
            string("title", "Issue title (short)")
            integer("issue_number", "Existing issue/PR number to comment on instead of creating an issue")
        },
    )

    override fun sensitivity(input: JsonObject) = Sensitivity.CONFIRM

    override fun describe(input: JsonObject): String {
        val issue = runCatching { input.issueNumber() }.getOrNull()?.let { " #$it" }.orEmpty()
        return "Claude Code · ${input.stringOrNull("repo")}$issue : ${input.stringOrNull("instruction")?.take(80)}"
    }

    /** 12, "12" or "#12". Anything else is refused: a new issue must not be opened by mistake. */
    private fun JsonObject.issueNumber(): Int? {
        val raw = stringOrNull("issue_number") ?: return null
        return raw.removePrefix("#").trim().toIntOrNull()?.takeIf { it > 0 }
            ?: throw ToolInputException("issue_number must be the number of an existing issue or PR, got '$raw'")
    }

    override suspend fun execute(input: JsonObject): ToolOutput {
        val repo = input.repo()
        val instruction = input.requireString("instruction")
        val body = "@claude $instruction\n\n_Demandé depuis Lumen._"
        val existing = input.issueNumber()
        val created = if (existing != null) {
            gh.post("repos/$repo/issues/$existing/comments", buildJsonObject { put("body", body) })
        } else {
            gh.post(
                "repos/$repo/issues",
                buildJsonObject {
                    put("title", input.stringOrNull("title") ?: instruction.take(70))
                    put("body", body)
                },
            )
        }
        return ToolOutput.ok(
            "Claude Code task submitted: ${created.url()}. It runs asynchronously in GitHub Actions " +
                "(requires anthropics/claude-code-action on the repo).",
        )
    }
}

/** Escape hatch for "any other action": raw REST call. Non-GET needs confirmation. */
class GitHubApiTool(private val gh: GitHubClient) : AssistantTool {
    override val spec = ToolSpec(
        "github_api",
        "Call any GitHub REST endpoint (https://docs.github.com/rest) when no dedicated tool fits: merge a PR, " +
            "add labels, list issues, delete a branch, create a release… Path without host, e.g. 'repos/o/r/pulls/3/merge'.",
        objectSchema {
            enum("method", "HTTP method", listOf("GET", "POST", "PATCH", "PUT", "DELETE"), required = true)
            string("path", "API path", required = true)
            freeObject("body", "JSON body")
        },
    )

    override fun sensitivity(input: JsonObject) =
        if (input.stringOrNull("method")?.uppercase() == "GET") Sensitivity.SAFE else Sensitivity.CONFIRM

    override fun describe(input: JsonObject) = "GitHub · ${input.stringOrNull("method")} ${input.stringOrNull("path")}"

    override suspend fun execute(input: JsonObject): ToolOutput {
        val method = input.requireString("method")
        // A read carries no body, and HTTP clients refuse one on a GET.
        val body = input["body"]?.takeUnless { it is JsonNull || method.uppercase() == "GET" }?.toString()
        val response = gh.raw(method, input.requireString("path"), body)
        val answer = readable(response.body)
        val cut = answer.length - MAX_BODY
        return ToolOutput.ok(
            "HTTP ${response.code}\n${answer.take(MAX_BODY)}" +
                if (cut > 0) "\n… [truncated, $cut more characters: ask for less with per_page and page]" else "",
        )
    }

    /**
     * Most of a GitHub answer is links back into the API and the same user record again and again:
     * without them a page of results fits in what the model reads. Links for people (html_url) stay.
     */
    private fun readable(body: String): String =
        runCatching { LenientJson.parseToJsonElement(body).withoutNoise(nested = false).toString() }.getOrDefault(body)

    private fun JsonElement.withoutNoise(nested: Boolean): JsonElement = when (this) {
        is JsonArray -> JsonArray(map { it.withoutNoise(nested = true) })
        is JsonObject -> if (nested && "login" in this) {
            getValue("login")
        } else {
            JsonObject(
                filter { (key, value) -> key !in NOISE && value.stringValue()?.startsWith(API_LINK) != true }
                    .mapValues { it.value.withoutNoise(nested = true) },
            )
        }
        else -> this
    }

    private companion object {
        const val MAX_BODY = 12_000
        const val API_LINK = "https://api.github.com/"
        val NOISE = setOf("node_id", "gravatar_id", "avatar_url")
    }
}

fun gitHubTools(gh: GitHubClient): List<AssistantTool> = listOf(
    ListReposTool(gh),
    CreateRepoTool(gh),
    CreateBranchTool(gh),
    CreatePullRequestTool(gh),
    ClaudeCodeTaskTool(gh),
    GitHubApiTool(gh),
)
