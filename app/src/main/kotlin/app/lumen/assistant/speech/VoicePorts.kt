package app.lumen.assistant.speech

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/** Port: what the assistant window needs from speech recognition. */
fun interface VoiceInput {
    /** One utterance per collection: events until a [SpeechEvent.Final] or a [SpeechEvent.Failed]. */
    fun listen(languageTag: String): Flow<SpeechEvent>
}

/** Port: what the assistant window needs from text-to-speech. */
interface VoiceOutput {
    /** True from the first queued sentence until the queue is empty or stopped. */
    val speaking: StateFlow<Boolean>

    /** Queues [text] after what is already being said. */
    fun say(text: String)

    /** Drops the queue and cuts the current sentence. */
    fun stop()

    suspend fun awaitIdle()
}
