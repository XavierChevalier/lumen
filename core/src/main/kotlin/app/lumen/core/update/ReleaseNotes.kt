package app.lumen.core.update

data class ReleaseNotesSection(val title: String, val items: List<String>)

/** Turns the changelog release-please writes in a GitHub release into something readable on a phone. */
object ReleaseNotes {
    // The sections release-please-config.json makes visible.
    private val titles = mapOf(
        "Features" to "Nouveautés",
        "Bug Fixes" to "Corrections",
        "Performance" to "Performances",
    )

    // " ([#12](https://…/issues/12))" and " ([abc1234](https://…/commit/abc1234))" after each item.
    private val reference = Regex("""\s*\(\[[^\]]*]\([^)]*\)\)""")
    private val link = Regex("""\[([^\]]*)]\([^)]*\)""")
    private val bullet = Regex("""^[*+-]\s+""")

    fun parse(body: String): List<ReleaseNotesSection> {
        val sections = mutableListOf<Pair<String, MutableList<String>>>()
        for (line in body.lines().map(String::trim)) {
            when {
                line.isEmpty() -> Unit
                line.startsWith("### ") -> clean(line.removePrefix("### ")).let { title ->
                    sections += (titles[title] ?: title) to mutableListOf()
                }
                // "## [0.2.0](compare url) (date)": the version is shown next to the notes already.
                line.startsWith("#") -> Unit
                else -> {
                    if (sections.isEmpty()) sections += "" to mutableListOf()
                    clean(line.replace(bullet, "")).takeIf { it.isNotEmpty() }?.let { sections.last().second += it }
                }
            }
        }
        // Merge commits put a change twice in the changelog (the merge and its commit): once is enough.
        return sections.filter { it.second.isNotEmpty() }.map { (title, items) -> ReleaseNotesSection(title, items.distinct()) }
    }

    private fun clean(text: String): String =
        text.replace(reference, "").replace(link, "$1").replace("**", "").replace("`", "").trim()
}
