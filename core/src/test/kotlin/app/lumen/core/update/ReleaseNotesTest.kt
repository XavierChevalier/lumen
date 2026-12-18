package app.lumen.core.update

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

class ReleaseNotesTest {
    @Test
    fun `a release-please changelog becomes titled lists without the link noise`() {
        val body = """
            ## [0.2.0](https://github.com/XavierChevalier/lumen/compare/v0.1.0...v0.2.0) (2026-12-17)


            ### Features

            * update Lumen from its settings screen ([#12](https://github.com/XavierChevalier/lumen/issues/12)) ([abc1234](https://github.com/XavierChevalier/lumen/commit/abc1234def))
            * **speech:** stop listening on `stop` ([def5678](https://github.com/XavierChevalier/lumen/commit/def5678))


            ### Bug Fixes

            * keep the reply when the screen rotates, closes [#9](https://github.com/XavierChevalier/lumen/issues/9) ([#14](https://github.com/XavierChevalier/lumen/issues/14))


            ### Performance

            * start faster ([0a1b2c3](https://github.com/XavierChevalier/lumen/commit/0a1b2c3))
        """.trimIndent()

        assertEquals(
            listOf(
                ReleaseNotesSection(
                    "Nouveautés",
                    listOf("update Lumen from its settings screen", "speech: stop listening on stop"),
                ),
                ReleaseNotesSection("Corrections", listOf("keep the reply when the screen rotates, closes #9")),
                ReleaseNotesSection("Performances", listOf("start faster")),
            ),
            ReleaseNotes.parse(body),
        )
    }

    @Test
    fun `hand-written notes are kept as they are`() {
        val body = "Première version publique.\n\n- installe-la par dessus l'ancienne\n\n### ⚠ BREAKING CHANGES\n\n* réglages remis à zéro"

        assertEquals(
            listOf(
                ReleaseNotesSection("", listOf("Première version publique.", "installe-la par dessus l'ancienne")),
                ReleaseNotesSection("⚠ BREAKING CHANGES", listOf("réglages remis à zéro")),
            ),
            ReleaseNotes.parse(body),
        )
    }

    @Test
    fun `an empty body or an empty section gives nothing to show`() {
        assertEquals(emptyList(), ReleaseNotes.parse(""))
        assertEquals(emptyList(), ReleaseNotes.parse("## [0.2.0](https://example.test) (2026-12-17)\n\n### Features\n"))
    }

    @Test
    fun `a change listed twice, once per merge commit, is shown once`() {
        // Body of the real v0.1.1 release.
        val body = "## [0.1.1](https://github.com/XavierChevalier/lumen/compare/v0.1.0...v0.1.1) (2026-12-17)\n\n\n" +
            "### Bug Fixes\n\n" +
            "* attach the APK to the release ([d656058](https://github.com/XavierChevalier/lumen/commit/d656058))\n" +
            "* attach the APK to the release ([815fe2c](https://github.com/XavierChevalier/lumen/commit/815fe2c))\n" +
            "* a late \"oui\" confirms the action ([cb8b36d](https://github.com/XavierChevalier/lumen/commit/cb8b36d))"

        assertEquals(
            listOf(
                ReleaseNotesSection(
                    "Corrections",
                    listOf("attach the APK to the release", "a late \"oui\" confirms the action"),
                ),
            ),
            ReleaseNotes.parse(body),
        )
    }
}
