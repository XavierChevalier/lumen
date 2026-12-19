package app.lumen.core.jeeves

/**
 * The Lumen gateway of a Jeeves home server: Claude Code behind an HTTP API, reached over the
 * tailnet. It answers questions (`POST /v1/messages`, the Anthropic Messages API) and runs coding
 * tasks (`/v1/tasks`) on the owner's Claude subscription.
 */
data class JeevesConfig(val baseUrl: String, val token: String) {
    val isConfigured: Boolean
        get() = baseUrl.isNotBlank() && token.isNotBlank()
}
