package nodellm.gateway

import com.google.gson.JsonObject
import kotlin.math.abs

private fun meaning(kind: SensorKind, vararg values: Double, maximum: Double? = null): String? = kind.meaning(values.toList(), maximum)

private fun line(kind: SensorKind, values: List<Double>, available: Boolean = true, maximum: Double? = null, details: Boolean = false): String =
    SensorsBridge.line(SensorReading(kind, values, available, maximum), details)

private fun declaration(index: Int) = SensorDeclaration("S$index", "Vendor", "android.sensor.t$index")

/** A realistic phone with thirteen kinds: pressure, temperature and humidity are missing, the rest report values. */
private val REALISTIC = listOf(
    SensorReading(SensorKind.AMBIENT_LIGHT, listOf(120.0), true),
    SensorReading(SensorKind.PRESSURE, emptyList(), false),
    SensorReading(SensorKind.PROXIMITY, listOf(0.0), true, maximum = 5.0),
    SensorReading(SensorKind.ACCELEROMETER, listOf(0.1, -9.81, 0.3), true),
    SensorReading(SensorKind.AMBIENT_TEMPERATURE, emptyList(), false),
    SensorReading(SensorKind.RELATIVE_HUMIDITY, emptyList(), false),
    SensorReading(SensorKind.GYROSCOPE, listOf(0.0, 0.0, 0.01), true),
    SensorReading(SensorKind.MAGNETIC_FIELD, listOf(20.0, 20.0, 20.0), true),
    SensorReading(SensorKind.COMPASS_HEADING, listOf(45.0), true),
    SensorReading(SensorKind.GRAVITY, listOf(0.0, 0.0, 9.81), true),
    SensorReading(SensorKind.LINEAR_ACCELERATION, listOf(0.02, 0.01, 0.03), true),
    SensorReading(SensorKind.ROTATION_VECTOR, listOf(0.01, 0.02, 0.7), true),
    SensorReading(SensorKind.SIGNIFICANT_MOTION, emptyList(), true))

/** The exact default answer for [REALISTIC]: the length bound and the wording are both checked against it. */
private val REALISTIC_DEFAULT = listOf(
    "Phone sensors, read now (10 of 13 available):",
    "- ambient light: 120 lx — normal indoor light.",
    "- proximity: 0 cm — something is near the screen.",
    "- accelerometer: 0.1/-9.81/0.3 m/s² — steady, upside down (portrait).",
    "- gyroscope: 0/0/0.01 rad/s — still, not rotating.",
    "- magnetic field: 20/20/20 µT — within the usual Earth field range of 25 to 65 µT.",
    "- compass heading: 45° — bearing north-east (approximate).",
    "- gravity: 0/0/9.81 m/s² — lying flat, screen up.",
    "- linear acceleration: 0.02/0.01/0.03 m/s² — still.",
    "- rotation vector: 0.01/0.02/0.7. Used for: orientation in space for AR or games.",
    "- significant motion: event-based, not read now. Used for: noticing walking or riding in a vehicle.",
    "Not on this phone: pressure (altitude/weather), temperature, humidity.").joinToString("\n")

/**
 * Host check: the sensor meanings, purposes, the default one-line-per-sensor answer, the `details` answer with the
 * inventory, argument validation and the output bounds, with pure values and fake sources and no phone. Thresholds are
 * the bands documented in SensorsBridge.kt.
 */
fun main() {
    val tool = FakeServices().tools { 0L }.find("sensors_read")!!
    check(tool.description.length <= 200) { "sensors_read description stays within 200 characters" }
    check(tool.description.contains("Use ") && tool.description.contains("Not ") && tool.description.contains("details=true")) {
        "the description says when to use the tool, when not, and names details"
    }
    check(tool.schema.toString().contains("\"details\"") && tool.schema.toString().contains("\"boolean\"")) { "details is a boolean argument" }
    check(SensorKind.entries.size == 13) { "thirteen sensor kinds are reported" }
    for (kind in SensorKind.entries) {
        check(kind.purpose.isNotBlank() && !kind.purpose.endsWith(".") && kind.purpose.split(" ").size <= 8) { "${kind.label} has a short purpose phrase" }
        check(line(kind, emptyList(), available = false, details = true) == "- ${kind.label}: not on this phone; cannot be used for ${kind.purpose}.") {
            "${kind.label} unavailable detail names what the phone cannot do"
        }
        check(line(kind, emptyList(), available = false) == "- ${kind.label}: not on this phone.") { "${kind.label} unavailable default is one short line" }
    }
    check(SensorKind.PRESSURE.hint == "altitude/weather" && SensorKind.AMBIENT_TEMPERATURE.hint == null) { "only pressure carries a hint" }

    // Ambient light: band edges (lux). Under 1 dark, under 50 dim indoor, under 500 normal indoor, under 10,000 bright, else daylight.
    val lightEdges = listOf(0.999 to "dark", 1.0 to "dim indoor", 49.99 to "dim indoor", 50.0 to "normal indoor",
        499.9 to "normal indoor", 500.0 to "bright indoors", 9_999.9 to "bright indoors", 10_000.0 to "daylight")
    for ((lux, words) in lightEdges) check(meaning(SensorKind.AMBIENT_LIGHT, lux)?.startsWith(words) == true) { "light $lux lx reads as $words" }

    // Pressure: standard atmosphere, sea-level reference 1013.25 hPa, labelled approximate.
    check(abs(altitudeMetres(1013.25)) < 0.001) { "sea-level pressure is zero metres" }
    check(altitudeMetres(899.0) in 990.0..1010.0) { "899 hPa is about 1000 m" }
    check(altitudeMetres(500.0) in 5550.0..5600.0) { "500 hPa is about 5.6 km" }
    check(meaning(SensorKind.PRESSURE, 1013.25)?.startsWith("about 0 m above sea level") == true) { "pressure at sea level says about 0 m" }
    check(meaning(SensorKind.PRESSURE, 899.0)!!.contains("approximate; weather shifts it")) { "altitude says it is approximate" }
    check(meaning(SensorKind.PRESSURE, 0.0) == null && meaning(SensorKind.PRESSURE, Double.NaN) == null) { "no altitude from a non-positive or non-finite pressure" }

    // Proximity: near under the sensor's maximum range; no meaning without a positive maximum.
    check(meaning(SensorKind.PROXIMITY, 0.0, maximum = 5.0) == "something is near the screen") { "0 cm with a 5 cm range is near" }
    check(meaning(SensorKind.PROXIMITY, 4.9, maximum = 5.0) == "something is near the screen") { "just under the range is near" }
    check(meaning(SensorKind.PROXIMITY, 5.0, maximum = 5.0) == "nothing close in front of the screen") { "the maximum range is far" }
    check(meaning(SensorKind.PROXIMITY, 0.0) == null && meaning(SensorKind.PROXIMITY, 0.0, maximum = 0.0) == null) { "unknown range gives no meaning" }

    // Accelerometer: steady orientation from the gravity direction, and a 1.5 m/s² deviation as being moved.
    val orientations = listOf(
        listOf(0.0, 0.0, 9.81) to "steady, lying flat, screen up",
        listOf(0.0, 0.0, -9.81) to "steady, lying flat, screen down",
        listOf(0.0, 9.81, 0.0) to "steady, upright (portrait)",
        listOf(0.0, -9.81, 0.0) to "steady, upside down (portrait)",
        listOf(9.81, 0.0, 0.0) to "steady, on its side (landscape), right edge up",
        listOf(-9.81, 0.0, 0.0) to "steady, on its side (landscape), left edge up",
        listOf(6.94, 0.0, 6.94) to "steady, tilted, neither flat nor upright",
        listOf(0.0, 0.0, 11.2) to "steady, lying flat, screen up")
    for ((values, words) in orientations) check(SensorKind.ACCELEROMETER.meaning(values, null) == words) { "accelerometer $values reads as $words" }
    check(SensorKind.ACCELEROMETER.meaning(listOf(0.0, 0.0, 11.4), null)!!.startsWith("being moved or shaken")) { "1.59 m/s² away from gravity is being moved" }
    check(SensorKind.ACCELEROMETER.meaning(listOf(0.0, 0.0, 15.0), null)!!.startsWith("being moved or shaken")) { "a strong shake is being moved" }

    // Gyroscope, rad/s: under 0.05 still, under 1.0 slow, 1.0 and above quick.
    check(meaning(SensorKind.GYROSCOPE, 0.0, 0.0, 0.01) == "still, not rotating") { "0.01 rad/s is still" }
    check(meaning(SensorKind.GYROSCOPE, 0.0, 0.0, 0.06) == "turning slowly") { "0.06 rad/s is slow turning" }
    check(meaning(SensorKind.GYROSCOPE, 0.0, 0.0, 0.99) == "turning slowly") { "0.99 rad/s is slow turning" }
    check(meaning(SensorKind.GYROSCOPE, 0.0, 0.0, 1.0)!!.startsWith("turning quickly")) { "1.0 rad/s is quick turning" }

    // Magnetic field, µT: the usual Earth field is 25 to 65 µT; outside it, interference is possible.
    check(meaning(SensorKind.MAGNETIC_FIELD, 20.0, 20.0, 20.0)!!.startsWith("within the usual Earth field range")) { "34.6 µT is within the Earth field" }
    check(meaning(SensorKind.MAGNETIC_FIELD, 0.0, 0.0, 25.0)!!.startsWith("within")) { "25 µT is the lower edge, within" }
    check(meaning(SensorKind.MAGNETIC_FIELD, 0.0, 0.0, 65.0)!!.startsWith("within")) { "65 µT is the upper edge, within" }
    check(meaning(SensorKind.MAGNETIC_FIELD, 0.0, 0.0, 65.5)!!.contains("magnetic interference is possible")) { "above 65 µT is interference" }
    check(meaning(SensorKind.MAGNETIC_FIELD, 0.0, 0.0, 10.0)!!.contains("magnetic interference is possible")) { "10 µT is interference" }

    // Compass heading, degrees: eight points centred on 45-degree steps; invalid headings give no meaning.
    val headings = listOf(0.0 to "north", 22.4 to "north", 22.5 to "north-east", 44.9 to "north-east", 67.5 to "east", 90.0 to "east",
        180.0 to "south", 337.4 to "north-west", 337.5 to "north", 359.9 to "north")
    for ((degrees, point) in headings) check(meaning(SensorKind.COMPASS_HEADING, degrees)?.startsWith("bearing $point ") == true) { "heading $degrees is $point" }
    check(meaning(SensorKind.COMPASS_HEADING, 360.0) == null && meaning(SensorKind.COMPASS_HEADING, -1.0) == null && meaning(SensorKind.COMPASS_HEADING, Double.NaN) == null) { "a heading outside 0 to 360 has no meaning" }

    // Gravity uses the same orientation words; linear acceleration without gravity: under 0.5 still, under 3.0 moving.
    check(meaning(SensorKind.GRAVITY, 0.0, 0.0, 9.81) == "lying flat, screen up") { "gravity gives the orientation" }
    check(meaning(SensorKind.LINEAR_ACCELERATION, 0.1, 0.0, 0.0) == "still") { "0.1 m/s² linear is still" }
    check(meaning(SensorKind.LINEAR_ACCELERATION, 0.5, 0.0, 0.0) == "moving") { "0.5 m/s² linear is moving" }
    check(meaning(SensorKind.LINEAR_ACCELERATION, 2.9, 0.0, 0.0) == "moving") { "2.9 m/s² linear is moving" }
    check(meaning(SensorKind.LINEAR_ACCELERATION, 3.0, 0.0, 0.0) == "being moved or shaken") { "3.0 m/s² linear is being moved" }

    // Temperature near the phone, humidity near the phone: plain words at the band edges.
    val temperatures = listOf(5.0 to "cold", 12.0 to "cool", 18.0 to "comfortable", 25.9 to "comfortable", 26.0 to "warm", 28.0 to "warm", 30.0 to "hot", 33.0 to "hot")
    for ((celsius, word) in temperatures) check(meaning(SensorKind.AMBIENT_TEMPERATURE, celsius)?.startsWith("$word;") == true) { "$celsius °C is $word" }
    val humidities = listOf(20.0 to "dry air", 30.0 to "comfortable humidity", 45.0 to "comfortable humidity", 60.0 to "humid air", 65.0 to "humid air", 70.0 to "very humid air", 80.0 to "very humid air")
    for ((percent, words) in humidities) check(meaning(SensorKind.RELATIVE_HUMIDITY, percent)?.startsWith(words) == true) { "$percent % is $words" }

    // Numbers: at most two decimals, trailing zeros dropped, vectors joined with "/", negative zero reads as zero.
    check(line(SensorKind.ACCELEROMETER, listOf(0.1, -9.81, 0.3)) == "- accelerometer: 0.1/-9.81/0.3 m/s² — steady, upside down (portrait).") { "vector values join with slashes" }
    check(line(SensorKind.AMBIENT_LIGHT, listOf(1234.5678)) == "- ambient light: 1234.57 lx — bright indoors or overcast daylight.") { "two decimals at most" }
    check(line(SensorKind.GYROSCOPE, listOf(0.0, 0.0, -0.001)) == "- gyroscope: 0/0/0 rad/s — still, not rotating.") { "negative zero reads as zero" }
    check(line(SensorKind.AMBIENT_TEMPERATURE, listOf(23.0)) == "- temperature: 23°C — comfortable; the phone's own heat can push it up.") { "temperature attaches its unit" }
    check(line(SensorKind.RELATIVE_HUMIDITY, listOf(41.5)) == "- humidity: 41.5% — comfortable humidity near the phone.") { "humidity attaches its unit" }

    // Lines: a meaning replaces the purpose by default; details adds it; a missing meaning keeps the purpose.
    check(line(SensorKind.AMBIENT_LIGHT, listOf(120.0)) == "- ambient light: 120 lx — normal indoor light.") { "a meaning replaces the purpose by default" }
    check(line(SensorKind.AMBIENT_LIGHT, listOf(120.0), details = true) == "- ambient light: 120 lx — normal indoor light. Used for: telling day, night or indoor light.") { "details adds the purpose" }
    check(line(SensorKind.ROTATION_VECTOR, listOf(0.1, 0.2, 0.3)) == "- rotation vector: 0.1/0.2/0.3. Used for: orientation in space for AR or games.") { "no meaning keeps the purpose" }
    check(line(SensorKind.SIGNIFICANT_MOTION, emptyList()) == "- significant motion: event-based, not read now. Used for: noticing walking or riding in a vehicle.") { "a trigger sensor is available, never waited for" }
    check(line(SensorKind.AMBIENT_LIGHT, emptyList(), details = true) == "- ambient light: present, no reading yet. Used for: telling day, night or indoor light.") { "a present sensor without a reading says so in details" }

    // Readings that cannot be trusted are refused; unavailable sensors ignore their values.
    check(runCatching { SensorsBridge.text(listOf(SensorReading(SensorKind.ACCELEROMETER, listOf(1.0), true))) }.isFailure) { "a short accelerometer reading is refused" }
    check(runCatching { SensorsBridge.text(listOf(SensorReading(SensorKind.PRESSURE, listOf(Double.NaN), true))) }.isFailure) { "a NaN reading is refused" }
    check(runCatching { SensorsBridge.text(listOf(SensorReading(SensorKind.SIGNIFICANT_MOTION, listOf(1.0), true))) }.isFailure) { "a trigger sensor with values is refused" }
    check(SensorsBridge.text(listOf(SensorReading(SensorKind.PRESSURE, listOf(Double.NaN), false))).contains("Not on this phone: pressure")) { "an unavailable sensor ignores its values" }

    // Default answer for a realistic phone: exact wording, one line per available sensor, one collapsed unavailable line, bounded.
    val defaultText = SensorsBridge.text(REALISTIC)
    check(defaultText == REALISTIC_DEFAULT) { "the default answer is the one-line-per-sensor table with the collapsed unavailable line" }
    check(defaultText.length <= 1800) { "the default answer stays within 1800 characters (was ${defaultText.length})" }
    check(defaultText.lines().count { it.contains("Used for:") } == 2) { "the default answer names purposes only where a reading has no meaning (rotation vector, significant motion)" }
    check(!defaultText.contains("Sensors this phone declares")) { "the default answer has no inventory" }

    // Silent sensors are one line; the default answer is the same with a declared inventory attached.
    val silent = SensorsBridge.text(listOf(SensorReading(SensorKind.AMBIENT_LIGHT, emptyList(), true), SensorReading(SensorKind.GRAVITY, emptyList(), true)))
    check(silent.lines().last() == "Present, no reading yet: ambient light, gravity.") { "silent sensors collapse into one line" }
    val many = (0 until 60).map { declaration(it) }
    check(SensorsBridge.text(REALISTIC, many) == REALISTIC_DEFAULT) { "the inventory stays out of the default answer" }

    // Details: a purpose on every line, each missing sensor named, and the inventory last.
    val details = SensorsBridge.text(REALISTIC, many, details = true)
    check(details.lines().filter { it.startsWith("- ") }.all { it.contains("Used for:") || it.contains("cannot be used for") }) { "details gives every sensor a purpose" }
    check(details.contains("- pressure: not on this phone; cannot be used for estimating altitude and weather trends.")) { "details names each missing sensor" }
    check(details.lines().last().startsWith("Sensors this phone declares: S0 (Vendor, android.sensor.t0); ")) { "the inventory is the last line of details" }
    check(details.contains("S39 (Vendor, android.sensor.t39)") && details.endsWith("; and 20 more.")) { "details lists the first 40 declared sensors and counts the rest" }
    check(details.length <= SensorsBridge.DETAILS_LIMIT) { "details stays within its limit (was ${details.length})" }

    // Inventory: deduplicated, capped at 40, and permission-gated types are named as not enabled.
    val one = SensorDeclaration("Light", "Vendor", "android.sensor.light")
    check(SensorsBridge.inventoryLine(listOf(one, one)).split("Light (").size == 2) { "a repeated declaration is listed once" }
    check(SensorsBridge.inventoryLine(emptyList()) == "Sensors this phone declares: none reported.") { "an empty inventory says none" }
    val capped = SensorsBridge.inventoryLine(many + many)
    check(capped.contains("S39 (Vendor, android.sensor.t39)") && !capped.contains("S40 (")) { "the first 40 distinct sensors are listed in device order" }
    check(capped.endsWith("; and 20 more.")) { "the remaining sensors are counted" }
    check(SensorsBridge.inventoryLine(listOf(SensorDeclaration("Step counter", "Vendor", "android.sensor.step_counter")))
        .contains("(Vendor, android.sensor.step_counter; needs an extra permission, not enabled)")) { "step counter is named as not enabled" }
    check(SensorsBridge.inventoryLine(listOf(SensorDeclaration("Bare", "", ""))) == "Sensors this phone declares: Bare.") { "a sensor with no vendor or type shows its name only" }
    val worstNames = (0 until 60).map { SensorDeclaration("N".repeat(60) + it, "V".repeat(30), "android.sensor.".repeat(3) + it) }
    val worst = SensorsBridge.text(REALISTIC, worstNames, details = true)
    check(worst.length <= SensorsBridge.DETAILS_LIMIT && worst.endsWith("Output shortened to fit the limit.")) { "a worst-case inventory is dropped with a note, within the details limit" }

    // Bounds: whole lines are kept and the note says what was shortened.
    val long = SensorsBridge.bounded(List(100) { "x".repeat(50) }, 1800)
    check(long.length <= 1800 && long.endsWith("Output shortened to fit the limit.") && long.lines().size > 2) { "bounded keeps whole lines within the limit" }
    check(SensorsBridge.bounded(listOf("a", "b"), 1800) == "a\nb") { "a short answer is unchanged" }

    // The tool: arguments are validated before any read; details=true answers with the details text; default answers with the default.
    val services = FakeServices(sensors = FakeSensors(REALISTIC, declared = many))
    val connection = BuiltinConnection(services.tools { 0L }, setOf(BuiltinService.SENSORS))
    val plain = connection.callWithImages("sensors_read", JsonObject())
    check(!plain.failed && plain.text == REALISTIC_DEFAULT) { "the default call answers with the default text" }
    val detailed = connection.callWithImages("sensors_read", JsonObject().apply { addProperty("details", true) })
    check(!detailed.failed && detailed.text == details) { "details=true answers with the details text and the inventory" }
    val off = connection.callWithImages("sensors_read", JsonObject().apply { addProperty("details", false) })
    check(!off.failed && off.text == REALISTIC_DEFAULT) { "details=false is the default" }
    val refused = connection.call("sensors_read", JsonObject().apply { addProperty("details", "yes") })
    check(refused.second && refused.first == "details must be true or false") { "a text details argument is refused" }
    check(connection.call("sensors_read", JsonObject().apply { addProperty("details", 1) }).second) { "a numeric details argument is refused" }
    check(services.sensors.reads == 3) { "one read per accepted call, none for a refused argument (reads: ${services.sensors.reads})" }

    // A platform that reports no inventory gets the default answer, even when details is asked for, without the list.
    val noInventory = FakeSensors(REALISTIC)
    check(SensorsBridge.text(noInventory.read(), noInventory.declared()) == REALISTIC_DEFAULT) { "a platform with no inventory gets the default answer" }
    check(!SensorsBridge.text(noInventory.read(), noInventory.declared(), details = true).contains("Sensors this phone declares")) { "details without an inventory has no inventory line" }

    println("Built-in sensor checks passed: short purposes and unavailable wording, light/pressure/proximity/orientation/motion/gyro/magnetic/compass/temperature/humidity bands, two-decimal values, default one-line table, collapsed unavailable and silent lines, details and inventory, argument validation, output bounds")
    println("Sample default sensors_read output (${defaultText.length} characters):\n" + defaultText)
}
