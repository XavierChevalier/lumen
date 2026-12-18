package app.lumen.core.tools.device

import java.net.URLEncoder

private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

enum class TravelMode(val id: String) {
    DRIVING("driving"),
    WALKING("walking"),
    BICYCLING("bicycling"),
    TRANSIT("transit"),
    ;

    companion object {
        fun from(id: String?) = entries.firstOrNull { it.id == id?.lowercase() } ?: DRIVING
    }
}

data class UriTarget(val uri: String, val packageName: String?)

object NavigationUris {
    const val GOOGLE_MAPS = "com.google.android.apps.maps"
    const val WAZE = "com.waze"

    /**
     * Ordered candidates: turn-by-turn first, universal web fallback last.
     * google.navigation has no transit mode → use the Maps directions URL for transit.
     */
    fun candidates(destination: String, mode: TravelMode, preferWaze: Boolean = false): List<UriTarget> {
        val q = enc(destination)
        val web = UriTarget(
            "https://www.google.com/maps/dir/?api=1&destination=$q&travelmode=${mode.id}&dir_action=navigate",
            null,
        )
        val waze = UriTarget("https://waze.com/ul?q=$q&navigate=yes", WAZE)
        if (mode == TravelMode.TRANSIT) return listOf(web.copy(packageName = GOOGLE_MAPS), web)
        val gmaps = UriTarget("google.navigation:q=$q&mode=${navMode(mode)}", GOOGLE_MAPS)
        return if (preferWaze && mode == TravelMode.DRIVING) listOf(waze, gmaps, web) else listOf(gmaps, web)
    }

    private fun navMode(mode: TravelMode) = when (mode) {
        TravelMode.WALKING -> "w"
        TravelMode.BICYCLING -> "b"
        else -> "d"
    }
}

object PhoneNumbers {
    /**
     * "06 12 34 56 78" + "33" → "+33612345678". Short codes ("36179", "114") are kept as dialled.
     * Returns null if not a plausible number, or if it needs a country code and none is set.
     */
    fun toE164(raw: String, defaultCountryCode: String): String? {
        val trimmed = raw.trim()
        val international = trimmed.startsWith("+") || trimmed.startsWith("00")
        // "+33 (0)6 12 34 56 78": the trunk zero is not dialled from abroad.
        val digits = (if (international) trimmed.replace(trunkZero, "") else trimmed).filter { it.isDigit() }
        val countryCode = defaultCountryCode.filter { it.isDigit() }.trimStart('0')
        return when {
            trimmed.startsWith("+") -> "+$digits".takeIf { digits.length >= MIN_DIGITS }
            international -> "+${digits.drop(2)}".takeIf { digits.length >= MIN_DIGITS + 2 }
            digits.startsWith("0") ->
                "+$countryCode${digits.drop(1)}".takeIf { digits.length >= MIN_DIGITS && countryCode.isNotEmpty() }
            digits.length in shortCode -> digits
            digits.length >= MIN_DIGITS -> "+$digits"
            else -> null
        }
    }

    fun looksLikeNumber(raw: String) = raw.isNotBlank() && raw.all { it.isDigit() || it in "+ .-()" } &&
        raw.count { it.isDigit() } >= shortCode.first

    private val trunkZero = Regex("\\(\\s*0\\s*\\)")
    private val shortCode = 3..6
    private const val MIN_DIGITS = 6
}
