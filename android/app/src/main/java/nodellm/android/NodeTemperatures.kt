package nodellm.android

import android.content.Context
import android.os.HardwarePropertiesManager
import java.io.File

/** Only public/readable probes; unavailable temperatures stay explicitly unavailable. */
class NodeTemperatures(private val context: Context) {
    fun snapshot(batteryC: Double?): List<Map<String, Any?>> {
        val readings = mutableListOf<Map<String, Any?>>()
        readings += mapOf("id" to "battery", "name" to "Battery", "celsius" to batteryC, "source" to "Android battery", "available" to (batteryC != null))
        val manager = context.getSystemService(HardwarePropertiesManager::class.java)
        for ((name, type) in listOf("CPU" to HardwarePropertiesManager.DEVICE_TEMPERATURE_CPU,
            "GPU" to HardwarePropertiesManager.DEVICE_TEMPERATURE_GPU, "Superficie" to HardwarePropertiesManager.DEVICE_TEMPERATURE_SKIN)) {
            val result = runCatching { manager.getDeviceTemperatures(type, HardwarePropertiesManager.TEMPERATURE_CURRENT).filter { it.isFinite() && it in -40f..150f } }
            val values = result.getOrNull().orEmpty()
            if (values.isEmpty()) readings += mapOf("id" to name.lowercase(), "name" to (if (name == "Superficie") "Skin" else name), "celsius" to null,
                "source" to "Android hardware", "available" to false,
                "reason" to if (result.exceptionOrNull() is SecurityException) "Android restricts readings to privileged services" else "Sensor is not exposed by the device")
            else values.forEachIndexed { index, value -> readings += mapOf("id" to "$name-$index", "name" to "${if (name == "Superficie") "Skin" else name} ${index + 1}",
                "celsius" to value, "source" to "Android hardware", "available" to true) }
        }
        File("/sys/class/thermal").listFiles()?.filter { it.name.startsWith("thermal_zone") }?.take(64)?.forEach { zone ->
            runCatching {
                val temperature = File(zone, "temp"); val label = File(zone, "type")
                if (temperature.canRead() && label.canRead()) {
                    val value = temperature.readText().trim().toDouble() / 1000
                    if (value.isFinite() && value in -40.0..150.0) readings += mapOf("id" to zone.name, "name" to label.readText().trim().take(80),
                        "celsius" to value, "source" to "Linux thermal", "available" to true)
                }
            }
        }
        return readings
    }
}
