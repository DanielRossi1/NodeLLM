package nodellm.android

import android.content.Context
import android.os.Build
import android.os.PowerManager
import nodellm.core.ThermalReading

/**
 * One platform thermal reading for the tuner: PowerManager status, headroom and the hottest CPU sensor. Unsupported fields
 * read as safe values. Stateless and uncached: callers decide how often to sample.
 */
class ThermalSampler(private val context: Context) {
    fun sample(): ThermalReading {
        val hottest = hottestCpu()
        return ThermalReading(status = thermalStatus(), headroom = thermalHeadroom(), cpuCelsius = hottest?.first, cpuSensor = hottest?.second)
    }

    /** Hottest readable CPU sensor with its source and name; null when the device exposes none to the app. */
    private fun hottestCpu(): Pair<Double, String>? = NodeTemperatures(context).snapshot(null)
        .filter { it["available"] == true && it["category"] == ThermalKind.CPU.name }
        .mapNotNull { reading -> (reading["celsius"] as? Number)?.toDouble()?.let { it to "${reading["source"]}: ${reading["name"]}" } }
        .maxByOrNull { it.first }

    private fun powerManager(): PowerManager = context.getSystemService(PowerManager::class.java)

    /** PowerManager status, 0 (NONE) before API 29. */
    private fun thermalStatus(): Int = if (Build.VERSION.SDK_INT >= 29) powerManager().currentThermalStatus else 0

    /** Headroom over the next 10 s; NaN before API 30 or when the device does not report it. */
    private fun thermalHeadroom(): Double = if (Build.VERSION.SDK_INT >= 30) {
        runCatching { powerManager().getThermalHeadroom(HEADROOM_FORECAST_SECONDS).toDouble() }.getOrDefault(Double.NaN)
    } else Double.NaN

    private companion object { const val HEADROOM_FORECAST_SECONDS = 10 }
}
