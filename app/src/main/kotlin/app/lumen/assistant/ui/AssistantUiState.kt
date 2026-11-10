package app.lumen.assistant.ui

import androidx.compose.runtime.Immutable

enum class Phase { IDLE, LISTENING, THINKING, SPEAKING }

@Immutable
data class ToolActivity(val id: String, val label: String, val status: Status) {
    enum class Status { RUNNING, DONE, FAILED }
}

@Immutable
data class Exchange(
    val id: Long,
    val user: String,
    val assistant: String = "",
    val tools: List<ToolActivity> = emptyList(),
)

@Immutable
data class AssistantUiState(
    val phase: Phase = Phase.IDLE,
    val partial: String = "",
    val level: Float = 0f,
    val exchanges: List<Exchange> = emptyList(),
    val confirmation: String? = null,
    val error: String? = null,
    val keyboard: Boolean = false,
)

/** UI intents. Keeps composables free of controller internals (ISP). */
interface AssistantActions {
    fun onOrbTap()

    fun onSubmitText(text: String)

    fun onToggleKeyboard()

    fun onConfirm(accepted: Boolean)
}
