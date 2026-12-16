package nodellm.gateway

import java.math.BigDecimal
import java.math.RoundingMode

/** The last known fix the phone stores. [accuracyMeters] is null when unknown; [ageMillis] is the time since the fix. */
data class LocationFix(val latitude: Double, val longitude: Double, val accuracyMeters: Float?, val ageMillis: Long)

/** The most recent stored fix, or null when the phone has none. It never requests a new fix. */
interface LocationSource {
    fun lastKnown(): LocationFix?
}

/** The location_last_known tool: one stored fix, coordinates rounded to 2 decimals (about 1 km). No tracking, no geocoding. */
internal object LocationBridge {
    private const val DECIMALS = 2
    private const val MILLIS_PER_SECOND = 1000L

    fun tool(source: LocationSource) = BuiltinTool("location_last_known",
        "The phone's last known location, rounded to about 1 km, with accuracy and age. Use when asked where the phone is. Not for live tracking or street addresses.",
        """{"type":"object","properties":{}}""", BuiltinService.LOCATION) { _ -> text(source.lastKnown()) }

    internal fun text(fix: LocationFix?): String {
        if (fix == null) return "No last known location is stored on this phone."
        require(fix.latitude in -90.0..90.0 && fix.longitude in -180.0..180.0) { "The stored location is not a valid position" }
        val accuracy = fix.accuracyMeters?.let { "about ${it.toInt()} m" } ?: "unknown"
        return "Last known location (coarse, rounded to $DECIMALS decimals):\n" +
            "latitude: ${rounded(fix.latitude)}, longitude: ${rounded(fix.longitude)}\n" +
            "accuracy: $accuracy\nage: ${fix.ageMillis.coerceAtLeast(0L) / MILLIS_PER_SECOND} seconds"
    }

    /** Half-up rounding of the decimal value, so 45.125 reads as 45.13 and -0.005 as -0.01. */
    internal fun rounded(value: Double): String = BigDecimal.valueOf(value).setScale(DECIMALS, RoundingMode.HALF_UP).toPlainString()
}
