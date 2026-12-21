package nodellm.gateway

import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * The sensor kinds the built-in tool reports. Each kind has its unit, the names of its values, a short [purpose] the phone
 * can use it for (a gerund phrase of at most about eight words), an optional [hint] naming what it helps with in the
 * collapsed "Not on this phone" line, and a plain [meaning] of the values, or null when the values have no simple meaning.
 * Trigger sensors (no values) are reported as available only.
 *
 * Thresholds are conservative and physically grounded; each meaning function documents its own bands.
 */
enum class SensorKind(
    val label: String,
    val unit: String,
    val valueNames: List<String>,
    val purpose: String,
    private val meaningOf: (values: List<Double>, maximum: Double?) -> String?,
    val hint: String? = null,
) {
    AMBIENT_LIGHT("ambient light", "lx", listOf("illuminance"),
        "telling day, night or indoor light",
        { v, _ -> lightMeaning(v[0]) }),
    PRESSURE("pressure", "hPa", listOf("pressure"),
        "estimating altitude and weather trends",
        { v, _ -> pressureMeaning(v[0]) }, hint = "altitude/weather"),
    PROXIMITY("proximity", "cm", listOf("distance"),
        "detecting something close to the screen",
        { v, maximum -> proximityMeaning(v[0], maximum) }),
    ACCELEROMETER("accelerometer", "m/s²", listOf("x", "y", "z"),
        "orientation and whether it is moving",
        { v, _ -> accelerationMeaning(v) }),
    AMBIENT_TEMPERATURE("temperature", "°C", listOf("temperature"),
        "telling how warm or cold it is",
        { v, _ -> temperatureMeaning(v[0]) }),
    RELATIVE_HUMIDITY("humidity", "%", listOf("humidity"),
        "telling how humid the air is",
        { v, _ -> humidityMeaning(v[0]) }),
    GYROSCOPE("gyroscope", "rad/s", listOf("x", "y", "z"),
        "detecting rotation and its speed",
        { v, _ -> rotationMeaning(v) }),
    MAGNETIC_FIELD("magnetic field", "µT", listOf("x", "y", "z"),
        "compass direction and interference checks",
        { v, _ -> magneticMeaning(v) }),
    /** Derived on the platform from the accelerometer and magnetic field together; there is no sensor of its own. */
    COMPASS_HEADING("compass heading", "°", listOf("heading"),
        "telling which way the phone points",
        { v, _ -> compassMeaning(v[0]) }),
    GRAVITY("gravity", "m/s²", listOf("x", "y", "z"),
        "telling the phone's tilt",
        { v, _ -> orientationWords(v) }),
    LINEAR_ACCELERATION("linear acceleration", "m/s²", listOf("x", "y", "z"),
        "detecting movement without gravity",
        { v, _ -> linearMeaning(v) }),
    ROTATION_VECTOR("rotation vector", "", listOf("x", "y", "z"),
        "orientation in space for AR or games",
        { _, _ -> null }),
    /** A trigger sensor: it reports only when a significant movement happens, so the tool never waits for it. */
    SIGNIFICANT_MOTION("significant motion", "", emptyList(),
        "noticing walking or riding in a vehicle",
        { _, _ -> null });

    /** The plain-language meaning of one reading's values, or null when none applies. */
    fun meaning(values: List<Double>, maximum: Double?): String? = meaningOf(values, maximum)
}

/**
 * One reading of a sensor. Unavailable sensors carry no values: nothing is invented for them. [maximum] is the sensor's
 * maximum range when the platform reports it (needed for proximity). Unit comes from [kind].
 */
data class SensorReading(val kind: SensorKind, val values: List<Double>, val available: Boolean, val maximum: Double? = null)

/** A sensor the device declares, as the platform names it. [type] is the platform's type string, such as "android.sensor.light". */
data class SensorDeclaration(val name: String, val vendor: String, val type: String)

/** A momentary read of every sensor kind the device reports. Kinds the device lacks come back with available = false. */
interface SensorsSource {
    fun read(): List<SensorReading>

    /** Every sensor the device declares, for the inventory line; null when the platform does not report them. */
    fun declared(): List<SensorDeclaration>? = null

    companion object {
        /** Placeholder until a platform implements the source; every call answers that the device cannot provide it. */
        val UNIMPLEMENTED: SensorsSource = object : SensorsSource {
            override fun read(): List<SensorReading> = throw ServiceUnavailable(NOT_IMPLEMENTED_ON_PLATFORM)
        }
    }
}

/**
 * The sensors_read tool: one momentary read of the phone's sensors. By default one short line per available sensor, the
 * unavailable and silent ones collapsed into one line each. `details` adds each sensor's purpose, the missing sensors one
 * by one, and the declared-sensor inventory. Output is bounded for small models; see [DEFAULT_LIMIT] and [DETAILS_LIMIT].
 */
internal object SensorsBridge {
    /** The most declared sensors listed; the rest are counted, not printed. */
    const val DECLARED_LIMIT = 40

    /** The longest default answer, in characters: a small on-device model must prefill it quickly. */
    const val DEFAULT_LIMIT = 1800

    /** The longest `details` answer, in characters. */
    const val DETAILS_LIMIT = 4000

    /** Declared types that need an extra permission the app does not request, so they are listed but never read. */
    private val PERMISSION_TYPES = setOf("android.sensor.step_counter", "android.sensor.step_detector")

    /** Units written directly after the number ("57%", "23°C"), without a space. */
    private val UNATTACHED_UNITS = setOf("%", "°", "°C")

    private const val TRUNCATION_NOTE = "Output shortened to fit the limit."

    fun tool(source: SensorsSource) = BuiltinTool("sensors_read",
        "Reads the phone's sensors now and names the ones it lacks. Use for environment or motion. Not for location or health data. details=true adds purposes and the declared list.",
        """{"type":"object","properties":{"details":{"type":"boolean","description":"true adds each sensor's purpose, every missing sensor and the declared-sensor list; default false"}}}""",
        BuiltinService.SENSORS) { arguments ->
        val details = BuiltinToolSet.boolean(arguments, "details", false)
        text(source.read(), if (details) source.declared() else null, details)
    }

    internal fun text(readings: List<SensorReading>, declared: List<SensorDeclaration>? = null, details: Boolean = false): String {
        readings.forEach { reading ->
            if (reading.available && reading.values.isNotEmpty()) require(reading.values.size == reading.kind.valueNames.size && reading.values.all { it.isFinite() }) {
                "The ${reading.kind.label} reading has the wrong number of values"
            }
        }
        val header = "Phone sensors, read now (${readings.count { it.available }} of ${readings.size} available):"
        val lines = if (details) readings.map { line(it, details = true) } + listOfNotNull(declared?.let { inventoryLine(it) })
        else collapsed(readings)
        return bounded(listOf(header) + lines, if (details) DETAILS_LIMIT else DEFAULT_LIMIT)
    }

    /** The default lines: one per available sensor with a value, then one line each for silent and missing sensors. */
    private fun collapsed(readings: List<SensorReading>): List<String> {
        val reported = readings.filter { it.available && !isSilent(it) }.map { line(it, details = false) }
        val silent = readings.filter(::isSilent).map { it.kind.label }
        val missing = readings.filter { !it.available }.map { reading -> reading.kind.hint?.let { "${reading.kind.label} ($it)" } ?: reading.kind.label }
        return reported +
            listOfNotNull(silent.takeIf { it.isNotEmpty() }?.let { "Present, no reading yet: ${it.joinToString(", ")}." }) +
            listOfNotNull(missing.takeIf { it.isNotEmpty() }?.let { "Not on this phone: ${it.joinToString(", ")}." })
    }

    /** Present and expecting values, but none arrived in time. Trigger sensors are never silent: they are event-based. */
    private fun isSilent(reading: SensorReading): Boolean =
        reading.available && reading.kind.valueNames.isNotEmpty() && reading.values.isEmpty()

    /**
     * Pure rendering of one sensor line. Values are joined with "/" for vectors, at most two decimals. The meaning follows
     * " — "; the purpose follows "Used for:" in details, or when a reading has no meaning, because then it adds the context.
     */
    internal fun line(reading: SensorReading, details: Boolean): String {
        val kind = reading.kind
        if (!reading.available) return if (details) "- ${kind.label}: not on this phone; cannot be used for ${kind.purpose}." else "- ${kind.label}: not on this phone."
        if (kind.valueNames.isEmpty()) return "- ${kind.label}: event-based, not read now. Used for: ${kind.purpose}."
        if (reading.values.isEmpty()) return "- ${kind.label}: present, no reading yet. Used for: ${kind.purpose}."
        val unit = if (kind.unit in UNATTACHED_UNITS || kind.unit.isEmpty()) kind.unit else " ${kind.unit}"
        val values = reading.values.joinToString("/", transform = ::format) + unit
        val meaning = kind.meaning(reading.values, reading.maximum)
        val head = "- ${kind.label}: $values" + (meaning?.let { " — $it" }.orEmpty()) + "."
        return if (details || meaning == null) "$head Used for: ${kind.purpose}." else head
    }

    /** Keeps whole lines while they fit in [limit]; when some are dropped, says so in the last line. */
    internal fun bounded(lines: List<String>, limit: Int): String {
        val whole = lines.joinToString("\n")
        if (whole.length <= limit) return whole
        val kept = mutableListOf<String>()
        var size = 0
        for (line in lines) {
            val next = size + (if (kept.isEmpty()) 0 else 1) + line.length
            if (next > limit - TRUNCATION_NOTE.length - 1) break
            kept += line
            size = next
        }
        return (kept + TRUNCATION_NOTE).joinToString("\n")
    }

    /** The declared sensors, deduplicated and capped at [DECLARED_LIMIT], in the order the device lists them. */
    internal fun inventoryLine(declared: List<SensorDeclaration>): String {
        val distinct = declared.distinct()
        if (distinct.isEmpty()) return "Sensors this phone declares: none reported."
        val shown = distinct.take(DECLARED_LIMIT).joinToString("; ") { declaration ->
            val identity = listOf(declaration.vendor, declaration.type).filter { it.isNotBlank() }.joinToString(", ")
            val note = if (declaration.type in PERMISSION_TYPES) "needs an extra permission, not enabled" else ""
            val inside = listOf(identity, note).filter { it.isNotEmpty() }.joinToString("; ")
            if (inside.isEmpty()) declaration.name else "${declaration.name} ($inside)"
        }
        val more = distinct.size - DECLARED_LIMIT
        return "Sensors this phone declares: $shown" + if (more > 0) "; and $more more." else "."
    }
}

// Thresholds and interpreters. Each band is documented where it is used; all inputs are SI units as the platform reports them.

private const val EARTH_GRAVITY = 9.81
private const val SEA_LEVEL_HPA = 1013.25
/** A reading this far (m/s²) from gravity, in magnitude, counts as the phone being moved or shaken. */
private const val MOTION_AWAY_FROM_GRAVITY = 1.5
/** The largest axis must carry at least this share of the total (cos of about 37 degrees) to count as flat or upright. */
private const val AXIS_SHARE_FOR_FLAT_OR_UPRIGHT = 0.8
private val COMPASS_POINTS = listOf("north", "north-east", "east", "south-east", "south", "south-west", "west", "north-west")

private fun List<Double>.magnitude(): Double = sqrt(sumOf { it * it })

/**
 * Ambient light, lux. Bands: under 1 is dark (covered, in a pocket, face down); under 50 is dim indoor light; under 500
 * is normal indoor light; under 10,000 is bright indoors or overcast daylight; 10,000 and above is daylight or sunlight.
 */
private fun lightMeaning(lux: Double): String = when {
    lux < 1.0 -> "dark: covered, in a pocket, or face down"
    lux < 50.0 -> "dim indoor light"
    lux < 500.0 -> "normal indoor light"
    lux < 10_000.0 -> "bright indoors or overcast daylight"
    else -> "daylight or direct sunlight"
}

/**
 * Pressure, hPa, converted with the standard-atmosphere formula h = 44330 * (1 - (p / 1013.25)^(1/5.255)). This is an
 * approximate altitude above sea level: weather changes the sea-level pressure and can move it by tens of metres.
 */
internal fun altitudeMetres(hPa: Double): Double = 44_330.0 * (1.0 - (hPa / SEA_LEVEL_HPA).pow(1.0 / 5.255))

private fun pressureMeaning(hPa: Double): String? =
    if (hPa > 0.0 && hPa.isFinite()) "about ${altitudeMetres(hPa).roundToInt()} m above sea level (approximate; weather shifts it)"
    else null

/**
 * Proximity, cm. Near when the distance is under the sensor's maximum range; many sensors report only 0 (near) or the
 * maximum (far). No meaning without a positive finite maximum range, because the far value is unknown.
 */
private fun proximityMeaning(centimetres: Double, maximum: Double?): String? {
    if (maximum == null || !maximum.isFinite() || maximum <= 0.0) return null
    return if (centimetres < maximum) "something is near the screen" else "nothing close in front of the screen"
}

/**
 * Accelerometer. The magnitude of the reading is gravity when the phone is steady. A magnitude 1.5 m/s² or more away
 * from 9.81 means the phone is being moved or shaken, and the orientation is not reported. Otherwise the gravity
 * direction gives the orientation.
 */
private fun accelerationMeaning(v: List<Double>): String {
    val away = abs(v.magnitude() - EARTH_GRAVITY)
    return if (away >= MOTION_AWAY_FROM_GRAVITY) "being moved or shaken (${format(away)} m/s² away from gravity)"
    else "steady, ${orientationWords(v)}"
}

/**
 * The orientation from the gravity direction, using the device axes (x right, y top, z out of the screen). The largest
 * axis must carry at least 0.8 of the total; otherwise the phone is tilted, neither flat nor upright.
 */
internal fun orientationWords(v: List<Double>): String {
    val (x, y, z) = Triple(v[0], v[1], v[2])
    val magnitude = v.magnitude()
    if (magnitude <= 0.0) return "no clear direction"
    val peak = max(abs(x), max(abs(y), abs(z)))
    return when {
        peak / magnitude < AXIS_SHARE_FOR_FLAT_OR_UPRIGHT -> "tilted, neither flat nor upright"
        abs(z) == peak -> if (z > 0) "lying flat, screen up" else "lying flat, screen down"
        abs(y) == peak -> if (y > 0) "upright (portrait)" else "upside down (portrait)"
        x > 0 -> "on its side (landscape), right edge up"
        else -> "on its side (landscape), left edge up"
    }
}

/** Temperature near the phone, °C. The phone's own heat can raise this reading, so the words are approximate. */
private fun temperatureMeaning(celsius: Double): String {
    val band = when {
        celsius < 10.0 -> "cold"
        celsius < 18.0 -> "cool"
        celsius < 26.0 -> "comfortable"
        celsius < 30.0 -> "warm"
        else -> "hot"
    }
    return "$band; the phone's own heat can push it up"
}

/** Relative humidity near the phone, %. Bands: under 30 dry; under 60 comfortable; under 70 humid; 70 and above very humid. */
private fun humidityMeaning(percent: Double): String = when {
    percent < 30.0 -> "dry air near the phone"
    percent < 60.0 -> "comfortable humidity near the phone"
    percent < 70.0 -> "humid air near the phone"
    else -> "very humid air near the phone"
}

/** Gyroscope, rad/s. Under 0.05 is still; under 1.0 is slow turning; 1.0 and above is quick turning (about 57 degrees per second). */
private fun rotationMeaning(v: List<Double>): String {
    val speed = v.magnitude()
    return when {
        speed < 0.05 -> "still, not rotating"
        speed < 1.0 -> "turning slowly"
        else -> "turning quickly (about 57 degrees per second or more)"
    }
}

/**
 * Magnetic field, µT. The usual Earth field is about 25 to 65 µT; a magnitude outside that range suggests magnetic
 * interference (speakers, cases with magnets, metal), so a compass reading may be off.
 */
private fun magneticMeaning(v: List<Double>): String {
    val strength = v.magnitude()
    return if (strength in 25.0..65.0) "within the usual Earth field range of 25 to 65 µT"
    else "outside the usual Earth field range of 25 to 65 µT: magnetic interference is possible and a compass reading may be off"
}

/** Compass heading, degrees from magnetic north, computed on the platform. Eight points of 45 degrees, centred on each point. */
private fun compassMeaning(degrees: Double): String? {
    if (!degrees.isFinite() || degrees < 0.0 || degrees >= 360.0) return null
    val point = COMPASS_POINTS[((degrees + 22.5) / 45.0).toInt() % COMPASS_POINTS.size]
    return "bearing $point (approximate)"
}

/** Linear acceleration without gravity, m/s². Under 0.5 is still; under 3.0 is moving; 3.0 and above is being moved or shaken. */
private fun linearMeaning(v: List<Double>): String {
    val motion = v.magnitude()
    return when {
        motion < 0.5 -> "still"
        motion < 3.0 -> "moving"
        else -> "being moved or shaken"
    }
}

/** At most two decimals, trailing zeros dropped ("120", "0.1", "-9.81"); negative zero reads as "0". */
private fun format(value: Double): String {
    val text = String.format(Locale.ROOT, "%.2f", value).trimEnd('0').trimEnd('.')
    return if (text == "-0") "0" else text
}
