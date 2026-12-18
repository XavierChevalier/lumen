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

/**
 * Pure classifier for spoken confirmations. Returns null when unclear: what it guards is sent
 * or hard to undo, so only an unreserved yes confirms.
 */
object YesNoClassifier {
    private val yes = setOf(
        "oui", "ouais", "ok", "okay", "d'accord", "dac", "vas y", "vasy", "go", "confirme",
        "confirmer", "envoie", "envoyer", "valide", "valider", "yes", "yep", "carrément", "bien sûr",
        "exactement", "c'est ça", "parfait",
    )
    private val no = setOf(
        "non", "nan", "annule", "annuler", "stop", "arrête", "laisse tomber", "no", "nope",
        "pas maintenant", "pas du tout", "pas question", "surtout pas", "attends",
    )

    /** Said before the answer itself: "euh oui", "mais non". */
    private val fillers = setOf("euh", "heu", "hum", "ben", "bah", "bon", "alors", "ah", "oh", "eh", "et", "mais")

    /** After a yes, these change what is being agreed to: "envoie pas", "ok mais change le texte". */
    private val reservations = setOf("pas", "mais")

    private val separators = Regex("[^\\p{L}\\p{N}']+")

    fun classify(utterance: String): Boolean? {
        val words = utterance.lowercase().replace('’', '\'').split(separators)
            .filter { it.isNotEmpty() }
            .dropWhile { it in fillers }
        val text = words.joinToString(" ")
        fun Set<String>.leads() = any { text == it || text.startsWith("$it ") }
        fun Set<String>.occurs() = any { " $text ".contains(" $it ") }
        return when {
            no.leads() -> false
            !yes.leads() -> null
            no.occurs() -> false
            words.any { it in reservations } -> null
            else -> true
        }
    }
}
