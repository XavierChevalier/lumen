package app.lumen.core.agent

import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import kotlin.test.assertEquals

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
}
