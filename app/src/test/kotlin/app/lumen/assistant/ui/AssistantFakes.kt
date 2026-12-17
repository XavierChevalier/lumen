package app.lumen.assistant.ui

import android.content.Intent
import app.lumen.assistant.device.HostWindow
import app.lumen.assistant.speech.SpeechEvent
import app.lumen.assistant.speech.VoiceInput
import app.lumen.assistant.speech.VoiceOutput
import app.lumen.core.agent.AssistantTool
import app.lumen.core.agent.Sensitivity
import app.lumen.core.agent.ToolOutput
import app.lumen.core.llm.ContentBlock
import app.lumen.core.llm.LlmClient
import app.lumen.core.llm.LlmRequest
import app.lumen.core.llm.LlmResponse
import app.lumen.core.llm.StopReason
import app.lumen.core.llm.ToolSpec
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.JsonObject

/** The recognizer, driven by the test. One utterance per [listen], like the real one. */
class FakeMicrophone : VoiceInput {
    private var utterance: Channel<SpeechEvent>? = null

    /** The language of every utterance listened to so far. */
    val languages = mutableListOf<String>()

    val isOpen: Boolean
        get() = utterance != null

    override fun listen(languageTag: String): Flow<SpeechEvent> = flow {
        val events = Channel<SpeechEvent>(Channel.UNLIMITED)
        utterance = events
        languages += languageTag
        try {
            emit(SpeechEvent.Ready)
            emitAll(events)
        } finally {
            if (utterance === events) utterance = null
        }
    }

    /** What the recognizer reports while the user is still talking. */
    fun hearing(partial: String, level: Float) {
        send(SpeechEvent.Level(level))
        send(SpeechEvent.Partial(partial))
    }

    /** The user said [text] and stopped talking. */
    fun hear(text: String) = end(SpeechEvent.Final(text))

    /** The recognizer gave up with a `SpeechRecognizer.ERROR_*` [code]. */
    fun fail(code: Int) = end(SpeechEvent.Failed(code))

    private fun end(event: SpeechEvent) {
        send(event)
        utterance?.close()
    }

    private fun send(event: SpeechEvent) {
        checkNotNull(utterance) { "The mic is closed: nobody is listening for $event" }.trySend(event)
    }
}

/** The speech engine: keeps "speaking" until the test says the queue was read, or until it is stopped. */
class FakeVoice : VoiceOutput {
    private val _speaking = MutableStateFlow(false)
    override val speaking: StateFlow<Boolean> = _speaking.asStateFlow()

    /** Everything handed to the engine, in order. */
    val said = mutableListOf<String>()

    override fun say(text: String) {
        if (text.isBlank()) return
        said += text
        _speaking.value = true
    }

    override fun stop() {
        _speaking.value = false
    }

    override suspend fun awaitIdle() {
        speaking.first { !it }
    }

    /** The engine reached the end of its queue. */
    fun finish() {
        _speaking.value = false
    }
}

/** The model, scripted one call at a time. A call nobody scripted fails the test. */
class ScriptedLlm : LlmClient {
    private val script = ArrayDeque<suspend (suspend (String) -> Unit) -> LlmResponse>()
    private var toolCalls = 0

    /** What the model was sent, one entry per call. */
    val requests = mutableListOf<LlmRequest>()

    override suspend fun complete(request: LlmRequest, onTextDelta: suspend (String) -> Unit): LlmResponse {
        requests += request.copy(messages = request.messages.toList())
        val next = script.removeFirstOrNull()
            ?: throw AssertionError("Unscripted model call: ${request.messages.last()}")
        return next(onTextDelta)
    }

    /** Next call: streams [deltas], then ends the turn. */
    fun answers(vararg deltas: String) = streams { deltas.forEach { delta(it) } }

    /** Next call: streams whatever [block] sends (it may wait in between), then ends the turn. */
    fun streams(block: suspend Stream.() -> Unit) {
        script += { emit ->
            val stream = Stream(emit).apply { block() }
            LlmResponse(listOf(ContentBlock.Text(stream.text.toString())), StopReason.END_TURN)
        }
    }

    /** Next call: asks for the tool [name], after streaming [saying] if any. */
    fun callsTool(name: String, saying: String = "") {
        val call = ContentBlock.ToolUse("call-${++toolCalls}", name, JsonObject(emptyMap()))
        script += { emit ->
            if (saying.isNotEmpty()) emit(saying)
            val text = ContentBlock.Text(saying).takeIf { saying.isNotEmpty() }
            LlmResponse(listOfNotNull(text, call), StopReason.TOOL_USE)
        }
    }

    /** Next call: fails with [error]. */
    fun fails(error: Exception) {
        script += { throw error }
    }

    class Stream(private val emit: suspend (String) -> Unit) {
        val text = StringBuilder()

        suspend fun delta(part: String) {
            text.append(part)
            emit(part)
        }
    }
}

class FakeTool(
    name: String,
    private val label: String = name,
    private val sensitivity: Sensitivity = Sensitivity.SAFE,
    private val run: suspend () -> ToolOutput = { ToolOutput.ok("done") },
) : AssistantTool {
    /** How many times the tool was really executed. */
    var runs = 0
        private set

    override val spec = ToolSpec(name, "fake $name", JsonObject(emptyMap()))

    override fun sensitivity(input: JsonObject) = sensitivity

    override fun describe(input: JsonObject) = label

    override suspend fun execute(input: JsonObject): ToolOutput {
        runs++
        return run()
    }
}

class FakeWindow : HostWindow {
    var dismissed = false
        private set

    override fun startExternal(intent: Intent) = Unit

    override fun dismiss() {
        dismissed = true
    }
}
