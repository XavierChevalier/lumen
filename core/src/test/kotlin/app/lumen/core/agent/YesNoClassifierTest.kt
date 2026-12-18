package app.lumen.core.agent

import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class YesNoClassifierTest {
    @ParameterizedTest
    @CsvSource(
        "oui, true",
        "Oui envoie-le, true",
        "OK., true",
        "vas-y, true",
        "d'accord, true",
        "non, false",
        "Non merci, false",
        "annule, false",
        "laisse tomber, false",
        "euh peut-être, ",
        "nanterre, ",
        "'', ",
    )
    fun classifies(utterance: String, expected: Boolean?) {
        assertEquals(expected, YesNoClassifier.classify(utterance))
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "oui mais non", "ok non attends", "oui attends", "bien sûr que non", "oui euh non annule",
            "envoie pas", "envoie pas ça", "ok mais change le texte", "oui mais rajoute bisous",
        ],
    )
    fun `a yes taken back or with a reservation never confirms`(utterance: String) {
        assertNotEquals(true, YesNoClassifier.classify(utterance))
    }

    @ParameterizedTest
    @ValueSource(strings = ["oui mais non", "ok non attends", "oui attends", "bien sûr que non"])
    fun `a yes followed by a refusal is a refusal`(utterance: String) {
        assertEquals(false, YesNoClassifier.classify(utterance))
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "ok vas-y", "vas y", "ouais ouais", "oui oui", "envoie-le", "d’accord", "c’est ça", "Oui… vas-y",
            "euh oui", "mais oui", "ben ouais", "ah oui", "oui s'il te plaît",
        ],
    )
    fun `spoken ways of saying yes confirm`(utterance: String) {
        assertEquals(true, YesNoClassifier.classify(utterance))
    }

    @ParameterizedTest
    @ValueSource(strings = ["annule ça", "pas du tout", "ah non", "mais non", "non non", "surtout pas", "Non… laisse"])
    fun `spoken ways of saying no decline`(utterance: String) {
        assertEquals(false, YesNoClassifier.classify(utterance))
    }

    @ParameterizedTest
    @ValueSource(strings = ["si", "pourquoi pas", "c'est qui", "euh", "mais", "okapi", "ouistiti"])
    fun `anything else is not an answer`(utterance: String) {
        assertEquals(null, YesNoClassifier.classify(utterance))
    }

    @ParameterizedTest
    @CsvSource("true, false, true", "true, true, true", "false, true, true", "false, false, false")
    fun `auto-confirm skips the question, otherwise the user decides`(auto: Boolean, userSaysYes: Boolean, expected: Boolean) =
        kotlinx.coroutines.test.runTest {
            var asked = 0
            val gate = PolicyConfirmationGate({ auto }) { asked++; userSaysYes }
            assertEquals(expected, gate.confirm(ConfirmationRequest("send_message", "SMS → Marie")))
            assertEquals(if (auto) 0 else 1, asked)
        }
}
