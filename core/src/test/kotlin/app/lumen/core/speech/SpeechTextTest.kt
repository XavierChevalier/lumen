package app.lumen.core.speech

import org.junit.jupiter.api.Test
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
}
