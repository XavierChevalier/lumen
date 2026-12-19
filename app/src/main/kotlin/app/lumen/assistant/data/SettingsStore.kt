package app.lumen.assistant.data

import android.content.Context
import androidx.core.content.edit
import app.lumen.core.llm.anthropic.AnthropicConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class AppSettings(
    val jeevesUrl: String = "",
    val jeevesToken: String = "",
    val anthropicKey: String = "",
    val model: String = AnthropicConfig.DEFAULT_MODEL,
    val perplexityKey: String = "",
    val homeAssistantUrl: String = "",
    val homeAssistantToken: String = "",
    val githubToken: String = "",
    val userName: String = "",
    val countryCode: String = "33",
    val language: String = "fr-FR",
    val voiceReplies: Boolean = true,
    val autoConfirm: Boolean = false,
    val autoSend: Boolean = true,
    val preferWaze: Boolean = false,
    val listenOnOpen: Boolean = true,
)

/** Single source of truth for settings. Secrets are Keystore-encrypted at rest. */
class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("lumen_settings", Context.MODE_PRIVATE)
    private val cipher = KeystoreCipher("lumen_secrets")
    private val state = MutableStateFlow(load())

    val flow: StateFlow<AppSettings> = state.asStateFlow()
    val current: AppSettings
        get() = state.value

    @Synchronized
    fun update(transform: (AppSettings) -> AppSettings) {
        val next = transform(current)
        save(next)
        state.value = next
    }

    private fun load() = AppSettings().let { d ->
        AppSettings(
            jeevesUrl = prefs.getString("jeeves_url", "").orEmpty(),
            jeevesToken = secret("jeeves_token"),
            anthropicKey = secret("anthropic_key"),
            model = prefs.getString("model", d.model) ?: d.model,
            perplexityKey = secret("perplexity_key"),
            homeAssistantUrl = prefs.getString("ha_url", "").orEmpty(),
            homeAssistantToken = secret("ha_token"),
            githubToken = secret("github_token"),
            userName = prefs.getString("user_name", "").orEmpty(),
            countryCode = prefs.getString("country_code", d.countryCode) ?: d.countryCode,
            language = prefs.getString("language", d.language) ?: d.language,
            voiceReplies = prefs.getBoolean("voice_replies", d.voiceReplies),
            autoConfirm = prefs.getBoolean("auto_confirm", d.autoConfirm),
            autoSend = prefs.getBoolean("auto_send", d.autoSend),
            preferWaze = prefs.getBoolean("prefer_waze", d.preferWaze),
            listenOnOpen = prefs.getBoolean("listen_on_open", d.listenOnOpen),
        )
    }

    private fun save(s: AppSettings) = prefs.edit {
        putString("jeeves_url", s.jeevesUrl)
        putString("jeeves_token", cipher.encrypt(s.jeevesToken))
        putString("anthropic_key", cipher.encrypt(s.anthropicKey))
        putString("model", s.model)
        putString("perplexity_key", cipher.encrypt(s.perplexityKey))
        putString("ha_url", s.homeAssistantUrl)
        putString("ha_token", cipher.encrypt(s.homeAssistantToken))
        putString("github_token", cipher.encrypt(s.githubToken))
        putString("user_name", s.userName)
        putString("country_code", s.countryCode)
        putString("language", s.language)
        putBoolean("voice_replies", s.voiceReplies)
        putBoolean("auto_confirm", s.autoConfirm)
        putBoolean("auto_send", s.autoSend)
        putBoolean("prefer_waze", s.preferWaze)
        putBoolean("listen_on_open", s.listenOnOpen)
    }

    private fun secret(key: String) = cipher.decrypt(prefs.getString(key, "").orEmpty())
}
