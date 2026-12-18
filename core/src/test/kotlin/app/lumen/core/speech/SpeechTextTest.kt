package app.lumen.core.speech

import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SpeechTextTest {
    @Test
    fun `emits sentences as soon as they complete`() {
        val chunker = SentenceChunker()
        assertTrue(chunker.push("La lumière du salon").isEmpty())
        assertEquals(listOf("La lumière du salon est éteinte."), chunker.push(" est éteinte. Autre"))
        assertEquals("Autre", chunker.flush())
        assertNull(chunker.flush())
    }

    @Test
    fun `does not split decimals or very short fragments`() {
        val chunker = SentenceChunker()
        val out = chunker.push("Oui. Il fait 3.5 degrés dehors ce matin. ")
        assertEquals(listOf("Oui. Il fait 3.5 degrés dehors ce matin."), out)
    }

    @Test
    fun `waits when terminal punctuation is last char`() {
        val chunker = SentenceChunker()
        assertTrue(chunker.push("Voilà ce que j'ai trouvé.").isEmpty())
        assertEquals(listOf("Voilà ce que j'ai trouvé."), chunker.push(" "))
    }

    @Test
    fun `newline is a boundary`() {
        assertEquals(listOf("Ok", "Suite"), SentenceChunker().push("Ok\nSuite\n"))
    }

    @Test
    fun `sanitize strips markdown, links and emoji but keeps degrees`() {
        val raw = "## Météo\n- **Grenoble** : 20°C ☀️ [détails](https://x.y) voir https://z.com `code`"
        assertEquals("Météo\nGrenoble : 20°C détails voir code", SpeechText.sanitize(raw))
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "Tu as rendez-vous avec M. Dupont à 15 heures.",
            "Le cabinet du Dr. Martin est fermé aujourd'hui.",
            "Le dernier roman de J. K. Rowling sort demain.",
            "Prends du pain, du lait, etc. au retour du travail.",
        ],
    )
    fun `does not cut a sentence after a title, an initial or an abbreviation`(sentence: String) {
        assertEquals(listOf(sentence), SentenceChunker().push("$sentence Ensuite"))
    }

    @Test
    fun `keeps times, decimals and web addresses inside their sentence`() {
        val sentence = "Il est 12:30, il fait 3,5 degrés d'après meteo.fr et 1.5 mm de pluie sont prévus !"
        assertEquals(listOf(sentence), SentenceChunker().push("$sentence Bonne journée"))
    }

    @Test
    fun `an ellipsis ends a sentence like a full stop`() {
        assertEquals(listOf("Je cherche encore…"), SentenceChunker().push("Je cherche encore… Voilà, c'est trouvé"))
    }

    @Test
    fun `a decimal split between two deltas is not cut`() {
        val chunker = SentenceChunker()
        assertTrue(chunker.push("La température est de 3.").isEmpty())
        assertEquals(listOf("La température est de 3.5 degrés."), chunker.push("5 degrés. "))
    }

    @Test
    fun `list items come out one by one`() {
        assertEquals(
            listOf("Voici la liste :", "- du pain", "- du lait"),
            SentenceChunker().push("Voici la liste :\n\n- du pain\n- du lait\n"),
        )
    }

    @Test
    fun `text without punctuation is only spoken at the end of the stream`() {
        val chunker = SentenceChunker()
        val text = "alors " + "et puis encore autre chose ".repeat(40).trim()
        assertTrue(chunker.push(text).isEmpty())
        assertEquals(text, chunker.flush())
    }

    @Test
    fun `reset drops what was not spoken yet`() {
        val chunker = SentenceChunker()
        chunker.push("Une réponse interrompue par")
        chunker.reset()
        assertEquals(listOf("Nouvelle réponse complète."), chunker.push("Nouvelle réponse complète. "))
        assertNull(chunker.flush())
    }

    @Test
    fun `sanitize drops source markers left by the web search`() {
        assertEquals(
            "Il pleuvra demain à Grenoble, selon Météo-France.",
            SpeechText.sanitize("Il pleuvra demain à Grenoble[1][2], selon Météo-France [3]."),
        )
    }

    @Test
    fun `sanitize reads bold italic and struck text without their marks`() {
        assertEquals(
            "C'est très important, pas faux du tout.",
            SpeechText.sanitize("C'est ***très important***, *pas* __faux__ ~~du tout~~."),
        )
    }

    @Test
    fun `sanitize removes emoji with a skin tone or joined together`() {
        assertEquals("C'est noté pour la famille.", SpeechText.sanitize("C'est noté 👍🏽 pour la famille 👨‍👩‍👧."))
    }

    @Test
    fun `sanitize keeps what is said aloud`() {
        val spoken = "Il fait 20 °C, 3 * 4 = 12, ça coûte 5 € soit 10 % de moins, home_call_service."
        assertEquals(spoken, SpeechText.sanitize(spoken))
    }

    @Test
    fun `sanitize drops a code block and keeps the sentence around it`() {
        assertEquals("Lance ceci : puis redémarre.", SpeechText.sanitize("Lance ceci : ```sh\nrm -rf build\n``` puis redémarre."))
    }
}
