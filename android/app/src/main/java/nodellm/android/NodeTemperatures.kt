package nodellm.android

import android.content.Context
import android.os.HardwarePropertiesManager
import java.io.File

/**
 * Temperature sensors with an explicit reason for each unavailable one. Android's HardwarePropertiesManager needs a
 * privileged permission, so for ordinary apps the sysfs thermal zones are the CPU source; each reading has a category.
 */
class NodeTemperatures(private val context: Context) {
    fun snapshot(batteryC: Double?): List<Map<String, Any?>> {
        val readings = mutableListOf<Map<String, Any?>>()
        readings += mapOf("id" to "battery", "name" to "Battery", "celsius" to batteryC, "source" to "Android battery", "available" to (batteryC != null))
        readings += hardwareReadings()
        val directory = File("/sys/class/thermal").listFiles()
        val samples = directory.orEmpty().filter { it.name.startsWith("thermal_zone") }
            .sortedBy { it.name.removePrefix("thermal_zone").toIntOrNull() ?: Int.MAX_VALUE }.take(128)
            .map { zone -> ThermalZoneSample(zone.name, SysfsFiles.read(File(zone, "type")), SysfsFiles.read(File(zone, "temp"))) }
        readings += ThermalZones.readings(samples)
        if (readings.none { it["category"] == ThermalKind.CPU.name && it["available"] == true }) {
            readings += ThermalZones.cpuUnavailable(directory != null, samples)
        }
        return readings
    }

    private fun hardwareReadings(): List<Map<String, Any?>> {
        val manager = context.getSystemService(HardwarePropertiesManager::class.java)
        val readings = mutableListOf<Map<String, Any?>>()
        for ((kind, type) in listOf(ThermalKind.CPU to HardwarePropertiesManager.DEVICE_TEMPERATURE_CPU,
            ThermalKind.GPU to HardwarePropertiesManager.DEVICE_TEMPERATURE_GPU, ThermalKind.SKIN to HardwarePropertiesManager.DEVICE_TEMPERATURE_SKIN)) {
            val name = kind.name.lowercase().replaceFirstChar { it.uppercase() }
            val result = runCatching { manager.getDeviceTemperatures(type, HardwarePropertiesManager.TEMPERATURE_CURRENT).filter { it.isFinite() && it in -40f..150f } }
            val values = result.getOrNull().orEmpty()
            if (values.isEmpty()) readings += mapOf("id" to name.lowercase(), "name" to name, "category" to kind.name, "celsius" to null,
                "source" to "Android hardware", "available" to false,
                "reason" to if (result.exceptionOrNull() is SecurityException) "Android restricts this sensor to privileged services" else "Sensor is not exposed by the device")
            else values.forEachIndexed { index, value -> readings += mapOf("id" to "${name.lowercase()}-$index", "name" to "$name ${index + 1}", "category" to kind.name,
                "celsius" to value, "source" to "Android hardware", "available" to true) }
        }
        return readings
    }
}
