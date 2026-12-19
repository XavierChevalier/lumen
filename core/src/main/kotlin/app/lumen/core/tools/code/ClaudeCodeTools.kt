package app.lumen.core.tools.code

import app.lumen.core.agent.AssistantTool
import app.lumen.core.agent.Sensitivity
import app.lumen.core.agent.ToolOutput
import app.lumen.core.json.ToolInputException
import app.lumen.core.json.objectSchema
import app.lumen.core.json.requireString
import app.lumen.core.json.stringOrNull
import app.lumen.core.llm.ToolSpec
import app.lumen.core.tools.github.GitHubClient
import app.lumen.core.tools.github.RepoRef
import kotlinx.serialization.json.JsonObject

/** [issueNumber]: an existing issue or pull request the instruction is about. */
data class CodeTask(
    val repo: String,
    val instruction: String,
    val title: String? = null,
    val issueNumber: Int? = null,
)

/** Port: a place where Claude Code works on a repository on its own and answers with a pull request. */
fun interface ClaudeCodeRunner {
    /** Hands [task] over. Returns what the model needs to know about it: where it runs, how to follow it. */
    suspend fun submit(task: CodeTask): String
}

/** Delegates real coding work to Claude Code, wherever [runner] has it run. */
class ClaudeCodeTaskTool(private val runner: ClaudeCodeRunner) : AssistantTool {
    override val spec = ToolSpec(
        "claude_code_task",
        "Ask Claude Code to implement something in a repository (write code, fix a bug, refactor, open a PR). " +
            "It works on its own, later, and opens a pull request. Use for any change that requires editing " +
            "code. Optionally point it at an existing issue/PR.",
        objectSchema {
            string("repo", "owner/name", required = true)
            string("instruction", "Detailed instruction for Claude Code", required = true)
            string("title", "Short title of the task")
            integer("issue_number", "Existing issue/PR number the instruction is about")
        },
    )

    override fun sensitivity(input: JsonObject) = Sensitivity.CONFIRM

    override fun describe(input: JsonObject): String {
        val issue = runCatching { input.issueNumber() }.getOrNull()?.let { " #$it" }.orEmpty()
        return "Claude Code · ${input.stringOrNull("repo")}$issue : ${input.stringOrNull("instruction")?.take(80)}"
    }

    /** 12, "12" or "#12". Anything else is refused: the task must not go on without the issue it is about. */
    private fun JsonObject.issueNumber(): Int? {
        val raw = stringOrNull("issue_number") ?: return null
        return raw.removePrefix("#").trim().toIntOrNull()?.takeIf { it > 0 }
            ?: throw ToolInputException("issue_number must be the number of an existing issue or PR, got '$raw'")
    }

    override suspend fun execute(input: JsonObject): ToolOutput = ToolOutput.ok(
        runner.submit(
            CodeTask(
                repo = RepoRef.parse(input.requireString("repo")),
                instruction = input.requireString("instruction"),
                title = input.stringOrNull("title"),
                issueNumber = input.issueNumber(),
            ),
        ),
    )
}

/** The GitHub Action answers on the issue it was asked in; Jeeves has to be asked how a task went. */
class ClaudeCodeTaskStatusTool(private val jeeves: JeevesTasks) : AssistantTool {
    override val spec = ToolSpec(
        "claude_code_task_status",
        "Tell how the coding tasks handed to Claude Code went: waiting, running, or over with the pull request " +
            "it opened (or the reason there is none). Without task_id: the latest tasks.",
        objectSchema { string("task_id", "Id given by claude_code_task") },
    )

    override fun describe(input: JsonObject) = "Claude Code · suivi des tâches"

    override suspend fun execute(input: JsonObject): ToolOutput =
        ToolOutput.ok(input.stringOrNull("task_id")?.let { jeeves.status(it) } ?: jeeves.latest())
}

/**
 * Coding tasks go to Jeeves when it is set up, else to the Claude Code GitHub Action of the
 * repository, which needs a GitHub token. With neither there is nobody to hand a task to.
 */
fun claudeCodeTools(jeeves: JeevesTasks?, github: GitHubClient?): List<AssistantTool> = when {
    jeeves != null -> listOf(ClaudeCodeTaskTool(jeeves), ClaudeCodeTaskStatusTool(jeeves))
    github != null -> listOf(ClaudeCodeTaskTool(GitHubActionRunner(github)))
    else -> emptyList()
}
