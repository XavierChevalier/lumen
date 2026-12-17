package app.lumen.assistant.speech

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

sealed interface SpeechEvent {
    data object Ready : SpeechEvent

    data class Level(val value: Float) : SpeechEvent

    data class Partial(val text: String) : SpeechEvent

    data class Final(val text: String) : SpeechEvent

    data class Failed(val code: Int) : SpeechEvent {
        val isSilence: Boolean
            get() = code == SpeechRecognizer.ERROR_NO_MATCH || code == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
    }
}

/** One utterance per collection. Must be collected on the main thread. */
class SpeechInput(private val context: Context) : VoiceInput {
    @Volatile
    private var onDeviceUsable = true

    override fun listen(languageTag: String): Flow<SpeechEvent> = callbackFlow {
        var recognizer: SpeechRecognizer? = null

        fun start(onDevice: Boolean) {
            recognizer?.destroy()
            recognizer = null
            val created = runCatching { RecognizerFactory.create(context, onDevice) }.getOrElse {
                trySend(SpeechEvent.Failed(SpeechRecognizer.ERROR_CLIENT))
                close()
                return
            }
            recognizer = created.apply {
                setRecognitionListener(
                    object : RecognitionListener {
                        override fun onReadyForSpeech(params: Bundle?) {
                            trySend(SpeechEvent.Ready)
                        }

                        override fun onRmsChanged(rmsdB: Float) {
                            trySend(SpeechEvent.Level(((rmsdB + 2f) / 12f).coerceIn(0f, 1f)))
                        }

                        override fun onPartialResults(partialResults: Bundle?) {
                            partialResults.best()?.let { trySend(SpeechEvent.Partial(it)) }
                        }

                        override fun onResults(results: Bundle?) {
                            trySend(SpeechEvent.Final(results.best().orEmpty()))
                            close()
                        }

                        override fun onError(error: Int) {
                            val languageIssue = error == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED ||
                                error == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE
                            if (onDevice && languageIssue) {
                                // On-device pack missing: switch to the cloud recognizer for good.
                                onDeviceUsable = false
                                start(onDevice = false)
                                return
                            }
                            trySend(SpeechEvent.Failed(error))
                            close()
                        }

                        override fun onBeginningOfSpeech() = Unit

                        override fun onBufferReceived(buffer: ByteArray?) = Unit

                        override fun onEndOfSpeech() = Unit

                        override fun onEvent(eventType: Int, params: Bundle?) = Unit
                    },
                )
                startListening(intent(languageTag))
            }
        }

        start(onDeviceUsable)
        awaitClose {
            recognizer?.cancel()
            recognizer?.destroy()
        }
    }

    private fun intent(languageTag: String) = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE, languageTag)
        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 900L)
        putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
    }

    private fun Bundle?.best(): String? =
        this?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.takeIf { it.isNotBlank() }
}
