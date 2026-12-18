package app.lumen.core.update

/** A released version, as in `versionName` ("0.10.2") or in a release tag ("v0.10.2"). */
data class AppVersion(val major: Int, val minor: Int, val patch: Int) : Comparable<AppVersion> {
    override fun compareTo(other: AppVersion): Int =
        compareValuesBy(this, other, AppVersion::major, AppVersion::minor, AppVersion::patch)

    override fun toString() = "$major.$minor.$patch"

    companion object {
        private val pattern = Regex("""v?(\d{1,9})\.(\d{1,9})\.(\d{1,9})""")

        fun parseOrNull(raw: String): AppVersion? =
            pattern.matchEntire(raw.trim())?.destructured?.let { (major, minor, patch) ->
                AppVersion(major.toInt(), minor.toInt(), patch.toInt())
            }
    }
}
