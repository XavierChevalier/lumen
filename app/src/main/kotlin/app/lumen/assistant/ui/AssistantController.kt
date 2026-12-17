package app.lumen.assistant.ui

import app.lumen.assistant.data.AppSettings
import app.lumen.assistant.device.AssistantHost
import app.lumen.assistant.speech.SpeechEvent
import app.lumen.assistant.speech.VoiceInput
import app.lumen.assistant.speech.VoiceOutput
import app.lumen.core.agent.AgentEvent
import app.lumen.core.agent.AssistantAgent
import app.lumen.core.agent.ConfirmationGate
import app.lumen.core.agent.ConfirmationRequest
import app.lumen.core.agent.ConversationMemory
import app.lumen.core.agent.PolicyConfirmationGate
import app.lumen.core.agent.PromptContext
import app.lumen.core.agent.SystemPrompt
import app.lumen.core.agent.ToolRegistry
import app.lumen.core.agent.YesNoClassifier
import app.lumen.core.llm.ChatMessage
import app.lumen.core.llm.LlmClient
import app.lumen.core.llm.LlmException
import app.lumen.core.speech.SentenceChunker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * Orchestrates one assistant window: mic → agent → streamed text + speech → confirmations.
 * Lives as long as the window; conversation context survives in [ConversationMemory].
 * All state mutations happen on the main thread.
 */
class AssistantController(
    private val scope: CoroutineScope,
    llm: LlmClient,
    tools: () -> ToolRegistry,
    private val memory: ConversationMemory,
    private val speechIn: VoiceInput,
    private val speechOut: VoiceOutput,
    private val settings: () -> AppSettings,
    private val promptContext: () -> PromptContext,
    private val host: AssistantHost,
    private val hasMicPermission: () -> Boolean,
) : AssistantActions, ConfirmationGate {

    private val _state = MutableStateFlow(AssistantUiState())
    val state: StateFlow<AssistantUiState> = _state.asStateFlow()

    private val agent = AssistantAgent(
        llm = llm,
        tools = tools,
        confirmation = PolicyConfirmationGate({ settings().autoConfirm }, this),
        systemPrompt = { SystemPrompt.build(promptContext()) },
    )

    private var listenJob: Job? = null
    private var turnJob: Job? = null
    private var pendingConfirmation: CompletableDeferred<Boolean>? = null
    private val chunker = SentenceChunker()
    private var separatorPending = false

    /** The model is done with the turn: only the reading of its answer is left. */
    private var answerComplete = false

    /** The reading was cut short while the answer was still streaming: the rest of it stays silent. */
    private var muted = false

    private val voice: Boolean
        get() = settings().voiceReplies

    /** Whether the answer in progress is read aloud. */
    private val speakAnswer: Boolean
        get() = voice && !muted

    fun onShown() {
        if (settings().listenOnOpen && hasMicPermission()) listen() else _state.update { it.copy(keyboard = true) }
    }

    fun dispose() {
        listenJob?.cancel()
        turnJob?.cancel()
        pendingConfirmation?.cancel()
        speechOut.stop()
    }

    // region Actions

    override fun onOrbTap() {
        when (_state.value.phase) {
            Phase.LISTENING -> stopListening()
            Phase.SPEAKING -> {
                speechOut.stop()
                if (answerComplete) {
                    // Barge-in: the turn was only waiting for the end of the reading.
                    turnJob?.cancel()
                    listen()
                } else {
                    muted = true
                }
            }
            Phase.THINKING -> cancelTurn()
            Phase.IDLE -> listen()
        }
    }

    override fun onSubmitText(text: String) {
        if (pendingConfirmation == null) {
            submit(text)
            return
        }
        val answer = YesNoClassifier.classify(text)
        if (answer != null) {
            onConfirm(answer)
        } else {
            // The text field is already empty again: say why nothing happened.
            _state.update { it.copy(error = "Réponds par oui ou par non.") }
        }
    }

    override fun onToggleKeyboard() {
        val toKeyboard = !_state.value.keyboard
        if (toKeyboard) stopListening()
        _state.update { it.copy(keyboard = toKeyboard) }
    }

    override fun onConfirm(accepted: Boolean) {
        // The question may still be read aloud at this point: the answer is in, cut it short.
        if (pendingConfirmation?.complete(accepted) == true) speechOut.stop()
    }

    // endregion

    // region Listening

    private fun listen() {
        if (!hasMicPermission()) {
            _state.update {
                it.copy(
                    phase = Phase.IDLE,
                    error = "Micro non autorisé : ouvre Lumen pour l'activer.",
                    keyboard = true,
                )
            }
            return
        }
        listenJob?.cancel()
        speechOut.stop()
        _state.update { it.copy(phase = Phase.LISTENING, partial = "", level = 0f, error = null) }
        listenJob = scope.launch {
            speechIn.listen(settings().language).collect { event ->
                when (event) {
                    is SpeechEvent.Level -> _state.update { it.copy(level = event.value) }
                    is SpeechEvent.Partial -> _state.update { it.copy(partial = event.text) }
                    is SpeechEvent.Final -> {
                        _state.update { it.copy(partial = "", level = 0f, phase = Phase.IDLE) }
                        heard(event.text)
                    }
                    is SpeechEvent.Failed -> _state.update {
                        it.copy(
                            phase = Phase.IDLE,
                            partial = "",
                            level = 0f,
                            error = if (event.isSilence) null else "Reconnaissance vocale indisponible (${event.code}).",
                        )
                    }
                    SpeechEvent.Ready -> Unit
                }
            }
            _state.update { if (it.phase == Phase.LISTENING) it.copy(phase = Phase.IDLE, level = 0f) else it }
        }
    }

    /** What was heard answers the pending confirmation if there is one, and is a request otherwise. */
    private fun heard(text: String) {
        if (pendingConfirmation != null) YesNoClassifier.classify(text)?.let(::onConfirm) else submit(text)
    }

    private fun stopListening() {
        listenJob?.cancel()
        listenJob = null
        _state.update { if (it.phase == Phase.LISTENING) it.copy(phase = Phase.IDLE, level = 0f) else it }
    }

    // endregion

    // region Turn

    private fun submit(text: String) {
        val utterance = text.trim()
        if (utterance.isEmpty()) {
            _state.update { it.copy(phase = Phase.IDLE) }
            return
        }
        turnJob?.cancel()
        speechOut.stop() // the previous answer may still be read aloud
        chunker.reset()
        separatorPending = false
        answerComplete = false
        muted = false
        val id = System.nanoTime()
        _state.update {
            it.copy(
                phase = Phase.THINKING,
                error = null,
                exchanges = (it.exchanges + Exchange(id, utterance)).takeLast(MAX_VISIBLE_EXCHANGES),
            )
        }
        turnJob = scope.launch {
            try {
                val result = agent.run(memory.snapshot() + ChatMessage.user(utterance)) { event ->
                    withContext(Dispatchers.Main.immediate) { onAgentEvent(id, event) }
                }
                memory.replace(result.transcript)
                updateExchange(id) { ex -> if (ex.assistant.isBlank()) ex.copy(assistant = result.finalText) else ex }
                if (speakAnswer) chunker.flush()?.let(speechOut::say)
                _state.update { it.copy(phase = if (speechOut.speaking.value) Phase.SPEAKING else Phase.IDLE) }
                answerComplete = true
                speechOut.awaitIdle()
                afterReply(result.finalText)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val message = humanize(e)
                updateExchange(id) { it.copy(assistant = message) }
                _state.update { it.copy(phase = Phase.IDLE, error = message) }
                if (voice) speechOut.say(message)
            }
        }
    }

    private fun cancelTurn() {
        turnJob?.cancel()
        speechOut.stop()
        _state.update { it.copy(phase = Phase.IDLE, confirmation = null) }
    }

    private fun afterReply(finalText: String) {
        when {
            host.launchedExternal -> host.current?.dismiss()
            voice && finalText.trimEnd().endsWith("?") && !_state.value.keyboard -> listen() // follow-up question
            else -> _state.update { it.copy(phase = Phase.IDLE) }
        }
    }

    private fun onAgentEvent(id: Long, event: AgentEvent) {
        when (event) {
            is AgentEvent.TextDelta -> {
                val delta = if (separatorPending) {
                    separatorPending = false
                    " " + event.text.trimStart()
                } else {
                    event.text
                }
                updateExchange(id) { it.copy(assistant = it.assistant + delta) }
                _state.update { if (it.phase == Phase.THINKING) it.copy(phase = Phase.SPEAKING) else it }
                if (speakAnswer) chunker.push(delta).forEach(speechOut::say)
            }
            AgentEvent.StepCompleted -> {
                if (speakAnswer) chunker.flush()?.let(speechOut::say)
                separatorPending = _state.value.exchanges.lastOrNull()?.assistant?.isNotBlank() == true
            }
            is AgentEvent.ToolStarted -> {
                // What was said before the action is read before it runs, and before its confirmation question.
                if (speakAnswer) chunker.flush()?.let(speechOut::say)
                updateExchange(id) {
                    it.copy(tools = it.tools + ToolActivity(event.callId, event.label, ToolActivity.Status.RUNNING))
                }
                _state.update { it.copy(phase = Phase.THINKING) }
            }
            is AgentEvent.ToolFinished -> updateExchange(id) { ex ->
                ex.copy(
                    tools = ex.tools.map {
                        if (it.id != event.callId) {
                            it
                        } else {
                            it.copy(status = if (event.output.isError) ToolActivity.Status.FAILED else ToolActivity.Status.DONE)
                        }
                    },
                )
            }
        }
    }

    private fun updateExchange(id: Long, transform: (Exchange) -> Exchange) = _state.update { s ->
        s.copy(exchanges = s.exchanges.map { if (it.id == id) transform(it) else it })
    }

    // endregion

    // region Confirmation (ConfirmationGate)

    override suspend fun confirm(request: ConfirmationRequest): Boolean = withContext(Dispatchers.Main.immediate) {
        val answer = CompletableDeferred<Boolean>()
        pendingConfirmation = answer
        _state.update { it.copy(confirmation = request.summary, phase = Phase.IDLE) }
        try {
            if (voice && !_state.value.keyboard) {
                speechOut.say(request.summary.replace("→", ",") + ". Je confirme ?")
                speechOut.awaitIdle()
                if (answer.isActive) listen()
            }
            answer.await()
        } finally {
            pendingConfirmation = null
            listenJob?.cancel()
            _state.update { it.copy(confirmation = null, phase = Phase.THINKING, partial = "", error = null) }
        }
    }

    // endregion

    private fun humanize(e: Exception): String = when (e) {
        is LlmException -> e.message ?: "Erreur du modèle."
        is IOException -> "Pas de connexion. Réessaie dans un instant."
        else -> e.message ?: "Quelque chose a échoué."
    }

    private companion object {
        const val MAX_VISIBLE_EXCHANGES = 3
    }
}
