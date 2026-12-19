package app.lumen.core.tools.code

import app.lumen.core.json.stringValue
import app.lumen.core.tools.github.GitHubClient
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Claude Code in GitHub Actions: anthropics/claude-code-action, installed on the repository,
 * reacts to "@claude" mentions in issues and pull requests.
 */
class GitHubActionRunner(private val gh: GitHubClient) : ClaudeCodeRunner {
    override suspend fun submit(task: CodeTask): String {
        val body = "@claude ${task.instruction}\n\n_Demandé depuis Lumen._"
        val created = if (task.issueNumber != null) {
            gh.post("repos/${task.repo}/issues/${task.issueNumber}/comments", buildJsonObject { put("body", body) })
        } else {
            gh.post(
                "repos/${task.repo}/issues",
                buildJsonObject {
                    put("title", task.title ?: task.instruction.take(70))
                    put("body", body)
                },
            )
        }
        return "Claude Code task submitted: ${created["html_url"].stringValue().orEmpty()}. It runs asynchronously in GitHub Actions " +
            "(requires anthropics/claude-code-action on the repo)."
    }
}
