package app.lumen.core.llm.anthropic

import app.lumen.core.http.HttpException
import app.lumen.core.json.asObjectOrNull
import app.lumen.core.json.stringValue
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlin.math.ceil

/**
 * An error reported by the API: a non-2xx response ([status] set) or an `error` event in a stream
 * that had started with a 200 ([status] null). Classified by [type] and [code], never by
 * [message], whose wording is not stable.
 */
internal data class AnthropicError(
    val status: Int?,
    val type: String?,
    val code: String?,
    val message: String?,
    val requestId: String?,
    val retryAfterMillis: Long? = null,
    val shouldRetry: Boolean? = null,
    val access: ClaudeAccess = ClaudeAccess.API_KEY,
) {
    private val spendLimitReached: Boolean
        get() = code?.endsWith("spend_limit_reached") == true

    // An empty prepaid balance answers 400 "invalid_request_error", with no error code:
    // only the sentence tells it apart from a malformed request.
    private val outOfCredit: Boolean
        get() = type == "billing_error" || status == 402 ||
            message?.contains("credit balance", ignoreCase = true) == true

    /** Worth sending the same request again shortly. The API's own `x-should-retry` verdict wins. */
    val transient: Boolean
        get() = when {
            // A spend cap answers 429 like a rate limit but keeps failing until the limit is raised.
            spendLimitReached -> false
            shouldRetry != null -> shouldRetry
            status != null -> status == 408 || status == 409 || status == 429 || status >= 500
            else -> type in TRANSIENT_TYPES
        }

    /** What the user hears: what happened and what to do, no status code, no JSON. */
    val userMessage: String
        get() = jeevesMessage ?: when {
            spendLimitReached ->
                "Le plafond de dépense du compte Anthropic est atteint. Augmente-le dans la console Anthropic."
            type == "authentication_error" || status == 401 ->
                "La clé API Anthropic est refusée. Vérifie-la dans les réglages."
            outOfCredit ->
                "Le compte Anthropic n'a plus de crédit ou a un problème de paiement. " +
                    "Vérifie-le dans la console Anthropic."
            type == "permission_error" || status == 403 ->
                "Cette clé API n'a pas le droit d'utiliser ce modèle. " +
                    "Vérifie la clé et le modèle dans les réglages."
            type == "not_found_error" || status == 404 ->
                "Le modèle choisi est introuvable avec cette clé. Corrige son nom dans les réglages."
            type == "request_too_large" || status == 413 ->
                "La demande est trop volumineuse pour Claude. Réessaie avec une demande plus courte."
            type == "rate_limit_error" || status == 429 ->
                "Trop de demandes à Claude pour l'instant. Réessaie dans ${retryDelayInWords()}."
            type == "overloaded_error" || status == 529 ->
                "Claude est surchargé en ce moment. Réessaie dans un instant."
            type == "timeout_error" || type == "api_error" || (status != null && status >= 500) ->
                "Le service Claude a un problème. Réessaie dans un instant."
            type == "invalid_request_error" || status == 400 ->
                "Claude n'a pas accepté la demande. Si ça se répète, vérifie le modèle dans les réglages."
            else -> "Claude a renvoyé une erreur inattendue. Réessaie dans un instant."
        }

    /**
     * What differs when Jeeves answers: the credential is its token, the account is a Claude
     * subscription with a usage limit instead of credit, and Claude Code has a login of its own.
     */
    private val jeevesMessage: String?
        get() = if (access != ClaudeAccess.JEEVES) {
            null
        } else {
            when {
                code == "usage_limit_reached" ->
                    "La limite d'utilisation de ton abonnement Claude est atteinte. " +
                        (retryAfterMillis?.let { "Réessaie dans ${retryDelayInWords()}." } ?: "Réessaie plus tard.")
                code == "claude_login_required" ->
                    "Claude Code n'est plus connecté à ton compte Claude sur Jeeves. Reconnecte-le, puis réessaie."
                type == "authentication_error" || status == 401 ->
                    "Jeeves refuse le jeton. Vérifie-le dans les réglages."
                type == "permission_error" || status == 403 ->
                    "Ton abonnement Claude n'a pas le droit d'utiliser ce modèle. Change-le dans les réglages."
                type == "not_found_error" ->
                    "Le modèle choisi est introuvable. Corrige son nom dans les réglages."
                // Not the gateway's own JSON: something else answers at that address.
                status == 404 ->
                    "Rien ne répond à cette adresse Jeeves. Vérifie-la dans les réglages."
                type == null && status != null && status >= 500 ->
                    "Jeeves a un problème et ne répond pas. Réessaie dans un instant."
                else -> null
            }
        }

    /** The technical side, for [app.lumen.core.llm.LlmException.detail]. */
    val detail: String
        get() = buildString {
            append(if (access == ClaudeAccess.JEEVES) "Jeeves" else "Anthropic")
            status?.let { append(" HTTP ").append(it) }
            type?.let { append(' ').append(it) }
            code?.let { append(" [").append(it).append(']') }
            message?.takeIf { it.isNotBlank() }?.let { append(": ").append(it.take(300)) }
            requestId?.let { append(" (").append(it).append(')') }
        }

    private fun retryDelayInWords(): String {
        val seconds = retryAfterMillis?.let { ceil(it / 1000.0).toLong() } ?: return "une minute"
        val minutes = (seconds + 59) / 60
        return when {
            seconds <= 1 -> "un instant"
            seconds < 90 -> "$seconds secondes"
            minutes < 90 -> "$minutes minutes"
            // A subscription's usage limit resets hours later.
            else -> "environ ${(minutes + 30) / 60} heures"
        }
    }

    companion object {
        private val TRANSIENT_TYPES = setOf("overloaded_error", "api_error", "rate_limit_error", "timeout_error")

        /** From the `{"type":"error","error":{…},"request_id":…}` body of a failed request or an `error` event. */
        fun parse(body: String, status: Int? = null, headers: Map<String, String> = emptyMap()): AnthropicError {
            // A proxy or the CDN can answer with HTML (413, 502): the status alone then decides.
            val root = try {
                Json.parseToJsonElement(body).asObjectOrNull()
            } catch (_: SerializationException) {
                null
            }
            val error = root?.get("error").asObjectOrNull()
            return AnthropicError(
                status = status,
                type = error?.get("type").stringValue(),
                code = error?.get("details").asObjectOrNull()?.get("error_code").stringValue(),
                message = error?.get("message").stringValue(),
                requestId = root?.get("request_id").stringValue() ?: headers["request-id"],
                retryAfterMillis = headers["retry-after"]?.trim()?.toDoubleOrNull()
                    ?.takeIf { it >= 0 }
                    ?.let { (it * 1000).toLong() },
                shouldRetry = headers["x-should-retry"]?.trim()?.lowercase()?.toBooleanStrictOrNull(),
            )
        }

        fun of(e: HttpException, access: ClaudeAccess = ClaudeAccess.API_KEY): AnthropicError =
            parse(e.body, e.code, e.headers).copy(access = access)
    }
}

/** An `error` event received in a stream that had started normally. */
internal class AnthropicStreamError(val error: AnthropicError) : Exception(error.detail)

/** The stream ended, or sent something unreadable, before the message was complete. */
internal class AnthropicStreamCut(reason: String) : Exception(reason)
