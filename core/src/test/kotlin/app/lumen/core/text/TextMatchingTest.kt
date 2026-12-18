package app.lumen.core.text

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TextMatchingTest {
    @Test
    fun `normalize strips accents, case and punctuation`() {
        assertEquals("lumiere du salon", TextMatching.normalize("  Lumière du Salon ! "))
    }

    @Test
    fun `exact beats prefix beats token beats typo`() {
        val exact = TextMatching.score("maps", "Maps")
        val prefix = TextMatching.score("what", "WhatsApp")
        val token = TextMatching.score("maps", "Google Maps")
        val typo = TextMatching.score("watsapp", "WhatsApp")
        assertEquals(1.0, exact)
        assertTrue(prefix > token)
        assertTrue(token > typo)
        assertTrue(typo > 0.5)
    }

    @Test
    fun `best returns ranked matches above threshold`() {
        val apps = listOf("Google Maps", "Messages", "Signal", "Waze")
        assertEquals(listOf("Google Maps"), TextMatching.best("maps", apps) { listOf(it) })
        assertTrue(TextMatching.best("zzzz", apps) { listOf(it) }.isEmpty())
    }

    @Test
    fun `articles and word order do not prevent a match`() {
        val names = listOf("Salon lumière plafond", "Cuisine", "Chambre")
        assertEquals(listOf("Salon lumière plafond"), TextMatching.best("la lumière du salon", names) { listOf(it) })
        assertEquals(listOf("Cuisine"), TextMatching.best("la cuisine", names) { listOf(it) })
    }

    @Test
    fun `a name made of an article still matches itself first`() {
        val apps = listOf("Le Monde", "Monde des jeux")
        assertEquals("Le Monde", TextMatching.best("le monde", apps) { listOf(it) }.first())
    }

    @Test
    fun `nothing matches an empty request`() {
        assertTrue(TextMatching.best(" ! ", listOf("Maps")) { listOf(it) }.isEmpty())
    }
}
