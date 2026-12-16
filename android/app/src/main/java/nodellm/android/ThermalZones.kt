package nodellm.android

/** Role of a temperature sensor, inferred from its name. OTHER covers names that match no known role. */
enum class ThermalKind { CPU, GPU, BATTERY, SKIN, OTHER }

/** One `/sys/class/thermal/thermal_zone*` entry; a null field means the app could not read that file. */
data class ThermalZoneSample(val id: String, val type: String?, val milliCelsius: String?)

/** Pure classification and reasons for sysfs thermal zones, so the rules are testable on the host. */
object ThermalZones {
    private val batteryName = Regex("batt|\\bbms\\b|fuel.?gauge")
    private val skinName = Regex("skin|case|shell|surface")
    private val gpuName = Regex("gpu|adreno|mali|g3d|pvr")
    private val cpuName = Regex("cpu|cluster|soc_thermal|kryo|little|prime")

    /** Kernel zone types are vendor-specific (cpu-0-0-usr, cpuss-0, mtktscpu, soc_thermal, big_cluster); matching is by name only. */
    fun classify(type: String): ThermalKind {
        val name = type.lowercase()
        return when {
            batteryName.containsMatchIn(name) -> ThermalKind.BATTERY
            skinName.containsMatchIn(name) -> ThermalKind.SKIN
            gpuName.containsMatchIn(name) -> ThermalKind.GPU
            cpuName.containsMatchIn(name) -> ThermalKind.CPU
            else -> ThermalKind.OTHER
        }
    }

    /** The kernel reports millidegrees Celsius; values outside a plausible sensor range are rejected. */
    fun celsius(milliCelsius: String?): Double? {
        val value = milliCelsius?.trim()?.toDoubleOrNull()?.div(1000) ?: return null
        return value.takeIf { it.isFinite() && it in -40.0..150.0 }
    }

    /** Readings of zones whose temperature could be read; the zone type names the sensor (the id when the type is unreadable). */
    fun readings(samples: List<ThermalZoneSample>): List<Map<String, Any?>> = samples.mapNotNull { sample ->
        val value = celsius(sample.milliCelsius) ?: return@mapNotNull null
        val type = sample.type?.trim().orEmpty()
        mapOf("id" to sample.id, "name" to type.ifEmpty { sample.id }.take(80), "category" to (if (type.isEmpty()) ThermalKind.OTHER else classify(type)).name,
            "celsius" to value, "source" to "Linux thermal", "available" to true)
    }

    /** Explicit CPU reading that says why no thermal zone provides one; the reason names what the app could not do. */
    fun cpuUnavailable(directoryListed: Boolean, samples: List<ThermalZoneSample>): Map<String, Any?> {
        val readable = readings(samples)
        val reason = when {
            !directoryListed -> "Android denies the app access to the thermal zone directory"
            samples.isEmpty() -> "The kernel exposes no thermal zones to the app"
            readable.isEmpty() && samples.all { it.milliCelsius == null } -> "Android denies the app read access to the thermal zone files"
            readable.isEmpty() -> "No thermal zone temperature could be read"
            else -> "No readable thermal zone is recognised as CPU on this device"
        }
        return mapOf("id" to "cpu-thermal", "name" to "CPU", "category" to ThermalKind.CPU.name, "celsius" to null,
            "source" to "Linux thermal", "available" to false, "reason" to reason)
    }
}
