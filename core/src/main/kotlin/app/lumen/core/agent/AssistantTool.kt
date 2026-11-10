package app.lumen.core.agent

import app.lumen.core.llm.ToolSpec
import kotlinx.serialization.json.JsonObject

enum class Sensitivity {
    /** Read-only or trivially reversible (lights, opening an app). */
    SAFE,

    /** Outgoing or hard to undo (messages, repo writes). Goes through [ConfirmationGate]. */
    CONFIRM,
}

data class ToolOutput(val content: String, val isError: Boolean = false) {
    companion object {
        fun ok(content: String) = ToolOutput(content)

        fun error(content: String) = ToolOutput(content, isError = true)
    }
}

/** One capability exposed to the model. Open/closed: add a class, register it, done. */
interface AssistantTool {
    val spec: ToolSpec

    fun sensitivity(input: JsonObject): Sensitivity = Sensitivity.SAFE

    /** Human-readable one-liner shown in the UI chip and the confirmation card. */
    fun describe(input: JsonObject): String = spec.name

    suspend fun execute(input: JsonObject): ToolOutput
}

class ToolRegistry(tools: List<AssistantTool>) {
    private val byName: Map<String, AssistantTool> = tools.associateBy { it.spec.name }

    init {
        require(byName.size == tools.size) { "Duplicate tool names: ${tools.map { it.spec.name }}" }
    }

    val specs: List<ToolSpec> = tools.map { it.spec }

    fun find(name: String): AssistantTool? = byName[name]
}
