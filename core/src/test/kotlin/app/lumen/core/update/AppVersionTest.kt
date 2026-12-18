package app.lumen.core.update

import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AppVersionTest {
    @Test
    fun `versions compare number by number, not as text`() {
        assertTrue(AppVersion(0, 10, 0) > AppVersion(0, 9, 2))
        assertTrue(AppVersion(1, 0, 0) > AppVersion(0, 99, 99))
        assertTrue(AppVersion(0, 2, 10) > AppVersion(0, 2, 9))
        assertEquals(0, AppVersion(0, 2, 0).compareTo(AppVersion(0, 2, 0)))
    }

    @Test
    fun `a release tag and a version name read the same`() {
        assertEquals(AppVersion(0, 10, 2), AppVersion.parseOrNull("v0.10.2"))
        assertEquals(AppVersion(0, 10, 2), AppVersion.parseOrNull(" 0.10.2\n"))
        assertEquals("0.10.2", AppVersion.parseOrNull("v0.10.2").toString())
    }

    @ParameterizedTest
    @ValueSource(strings = ["", "v", "latest", "1.2", "1.2.3.4", "1.2.x", "v1.2.3-rc1", "nightly-2026", "99999999999.0.0"])
    fun `a malformed version is not a version`(raw: String) {
        assertNull(AppVersion.parseOrNull(raw))
    }
}
