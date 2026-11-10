package app.lumen.assistant.system

import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognitionService
import android.speech.SpeechRecognizer
import app.lumen.assistant.speech.RecognizerFactory

/**
 * Being the default assistant makes Android route the system recognizer here. Pure proxy to the
 * on-device / Google recognizer so dictation in other apps keeps working.
 */
class AssistantRecognitionService : RecognitionService() {
    private var delegate: SpeechRecognizer? = null

    override fun onStartListening(recognizerIntent: Intent, listener: Callback) {
        release()
        delegate = runCatching { RecognizerFactory.create(this) }.getOrElse {
            runCatching { listener.error(SpeechRecognizer.ERROR_CLIENT) }
            return
        }.apply {
            setRecognitionListener(Forwarder(listener))
            startListening(recognizerIntent)
        }
    }

    override fun onStopListening(listener: Callback) {
        delegate?.stopListening()
    }

    override fun onCancel(listener: Callback) = release()

    override fun onDestroy() {
        release()
        super.onDestroy()
    }

    private fun release() {
        delegate?.cancel()
        delegate?.destroy()
        delegate = null
    }

    private class Forwarder(private val cb: Callback) : RecognitionListener {
        // Binder calls to a dead client throw RemoteException: nothing useful to do.
        private inline fun safe(block: () -> Unit) {
            runCatching(block)
        }

        override fun onReadyForSpeech(params: Bundle?) = safe { cb.readyForSpeech(params ?: Bundle()) }

        override fun onBeginningOfSpeech() = safe { cb.beginningOfSpeech() }

        override fun onRmsChanged(rmsdB: Float) = safe { cb.rmsChanged(rmsdB) }

        override fun onBufferReceived(buffer: ByteArray?) = safe { buffer?.let(cb::bufferReceived) }

        override fun onEndOfSpeech() = safe { cb.endOfSpeech() }

        override fun onError(error: Int) = safe { cb.error(error) }

        override fun onResults(results: Bundle?) = safe { cb.results(results ?: Bundle()) }

        override fun onPartialResults(partialResults: Bundle?) = safe { cb.partialResults(partialResults ?: Bundle()) }

        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }
}
