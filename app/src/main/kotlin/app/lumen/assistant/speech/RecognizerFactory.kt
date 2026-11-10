package app.lumen.assistant.speech

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.speech.RecognitionService
import android.speech.SpeechRecognizer

/**
 * Once Lumen is the default assistant, Android also routes the *default* recognizer to Lumen's
 * own RecognitionService. Creating a recognizer must therefore never resolve to ourselves.
 */
object RecognizerFactory {
    private val preferredPackages = listOf(
        "com.google.android.as", // Android System Intelligence (on-device)
        "com.google.android.googlequicksearchbox",
        "com.google.android.tts",
        "com.samsung.android.bixby.agent",
    )

    fun create(context: Context, allowOnDevice: Boolean = true): SpeechRecognizer =
        if (allowOnDevice && SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) {
            SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        } else {
            // Never null: the system default may be our own proxy → infinite self-binding.
            val external = externalService(context)
                ?: throw IllegalStateException("Aucun moteur de reconnaissance vocale externe installé")
            SpeechRecognizer.createSpeechRecognizer(context, external)
        }

    /** First recognition service that isn't ours, preferring Google's. Null = system default. */
    fun externalService(context: Context): ComponentName? {
        val services = context.packageManager
            .queryIntentServices(Intent(RecognitionService.SERVICE_INTERFACE), 0)
            .map { ComponentName(it.serviceInfo.packageName, it.serviceInfo.name) }
            .filter { it.packageName != context.packageName }
        return services.minByOrNull { c -> preferredPackages.indexOf(c.packageName).let { if (it < 0) 99 else it } }
    }
}
