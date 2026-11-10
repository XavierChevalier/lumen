package app.lumen.core.agent

data class ConfirmationRequest(val toolName: String, val summary: String)

/** Port: asks the user (UI tap or voice "oui"/"non"). */
fun interface ConfirmationGate {
    suspend fun confirm(request: ConfirmationRequest): Boolean
}

/** Decorator: skips the prompt when the user enabled auto-confirm. */
class PolicyConfirmationGate(
    private val autoConfirm: () -> Boolean,
    private val delegate: ConfirmationGate,
) : ConfirmationGate {
    override suspend fun confirm(request: ConfirmationRequest): Boolean =
        autoConfirm() || delegate.confirm(request)
}

/** Pure classifier for spoken confirmations. Returns null when unclear. */
object YesNoClassifier {
    private val yes = setOf(
        "oui", "ouais", "ok", "okay", "d'accord", "dac", "vas-y", "vasy", "go", "confirme",
        "confirmer", "envoie", "envoyer", "valide", "valider", "yes", "yep", "carrément", "bien sûr",
        "exactement", "c'est ça", "parfait",
    )
    private val no = setOf(
        "non", "nan", "annule", "annuler", "stop", "arrête", "laisse tomber", "no", "nope",
        "pas maintenant", "attends",
    )

    fun classify(utterance: String): Boolean? {
        val text = utterance.lowercase().replace(Regex("[.!?,]"), " ").replace(Regex("\\s+"), " ").trim()
        if (text.isEmpty()) return null
        fun Set<String>.leads() = any { text == it || text.startsWith("$it ") }
        val isNo = no.leads()
        val isYes = yes.leads()
        return when {
            isNo && !isYes -> false
            isYes && !isNo -> true
            else -> null
        }
    }
}
