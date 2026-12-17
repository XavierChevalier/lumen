package app.lumen.assistant.speech

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import app.lumen.core.speech.SpeechText
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** Queued, sentence-by-sentence TTS. Ducks other audio while speaking. */
class SpeechOutput(context: Context) : VoiceOutput {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANT)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        .setAudioAttributes(attributes)
        .build()

    private val pending = AtomicInteger(0)
    private val ids = AtomicLong(0)

    /** Bumped on stop(): late callbacks from interrupted utterances are ignored. */
    private val generation = AtomicInteger(0)
    private val backlog = mutableListOf<String>()
    private val _speaking = MutableStateFlow(false)
    override val speaking: StateFlow<Boolean> = _speaking.asStateFlow()

    @Volatile
    private var ready = false

    @Volatile
    private var failed = false
    private var locale: Locale = Locale.FRANCE

    private val tts: TextToSpeech = TextToSpeech(context.applicationContext) { status ->
        ready = status == TextToSpeech.SUCCESS
        if (!ready) {
            // No TTS engine: degrade to text-only instead of hanging in SPEAKING forever.
            failed = true
            synchronized(backlog) { backlog.clear() }
            idle()
        } else {
            configure()
            synchronized(backlog) {
                backlog.forEach(::speakNow)
                backlog.clear()
            }
        }
    }

    fun setLanguage(tag: String) {
        locale = Locale.forLanguageTag(tag)
        if (ready) configure()
    }

    override fun say(text: String) {
        if (failed) return
        val clean = SpeechText.sanitize(text)
        if (clean.isBlank()) return
        if (pending.getAndIncrement() == 0) {
            audio.requestAudioFocus(focus)
            _speaking.value = true
        }
        if (ready) speakNow(clean) else synchronized(backlog) { backlog += clean }
    }

    override fun stop() {
        generation.incrementAndGet()
        synchronized(backlog) { backlog.clear() }
        if (ready) tts.stop()
        idle()
    }

    override suspend fun awaitIdle() {
        speaking.first { !it }
    }

    fun shutdown() {
        stop()
        tts.shutdown()
    }

    private fun configure() {
        tts.setAudioAttributes(attributes)
        if (tts.isLanguageAvailable(locale) >= TextToSpeech.LANG_AVAILABLE) tts.language = locale
        tts.setOnUtteranceProgressListener(
            object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) = Unit

                override fun onDone(utteranceId: String?) = finished(utteranceId)

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) = finished(utteranceId)

                override fun onError(utteranceId: String?, errorCode: Int) = finished(utteranceId)

                override fun onStop(utteranceId: String?, interrupted: Boolean) = finished(utteranceId)
            },
        )
    }

    private fun speakNow(text: String) {
        val id = "${generation.get()}:${ids.incrementAndGet()}"
        if (tts.speak(text, TextToSpeech.QUEUE_ADD, null, id) != TextToSpeech.SUCCESS) finished(id)
    }

    private fun finished(utteranceId: String?) {
        if (utteranceId?.substringBefore(':') != generation.get().toString()) return
        if (pending.decrementAndGet() <= 0) idle()
    }

    private fun idle() {
        pending.set(0)
        if (_speaking.value) {
            _speaking.value = false
            audio.abandonAudioFocusRequest(focus)
        }
    }
}
