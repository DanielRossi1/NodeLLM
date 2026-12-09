package nodellm.android

import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.util.Log
import nodellm.core.ThermalBand
import nodellm.core.RestartableTimer
import nodellm.core.ThermalBands

/**
 * Thermal governor for inference: combines the PowerManager status listener with getThermalHeadroom(10 s) every
 * [POLL_SECONDS] s, classifies them with [ThermalBands] and publishes the band to the native decode loop (one atomic int,
 * native/thermal-band.hpp). The native loop applies the back-off; this class decides the band. Unsupported platform fields read as safe values.
 */
class ThermalGovernor(context: Context, private val publish: (Int) -> Unit = ::publishToNative) : AutoCloseable {
    private val power = context.getSystemService(PowerManager::class.java)
    private val timer = RestartableTimer(BackgroundThreads.factory("nodellm-thermal"))
    private val bands = ThermalBands()
    @Volatile private var status = 0
    @Volatile private var lastPublished = -1
    private val listener = PowerManager.OnThermalStatusChangedListener { value -> status = value; timer.execute(::evaluate) }
    private val listenerExecutor = java.util.concurrent.Executor { timer.execute(it) }

    val band: ThermalBand get() = bands.band

    /** Restartable: a service recreated in the same process starts a fresh timer after [close]. */
    fun start() {
        if (!timer.start(POLL_SECONDS, ::evaluate)) return
        lastPublished = -1
        if (Build.VERSION.SDK_INT >= 29) runCatching { status = power.currentThermalStatus; power.addThermalStatusListener(listenerExecutor, listener) }
    }

    private fun headroom(): Double = if (Build.VERSION.SDK_INT >= 30)
        runCatching { power.getThermalHeadroom(FORECAST_SECONDS).toDouble() }.getOrDefault(Double.NaN) else Double.NaN

    private fun evaluate() = runCatching {
        val next = bands.update(status, headroom())
        if (next.level != lastPublished) {
            Log.i("NodeLLM", "Thermal band ${next.name} (status=$status)")
            publish(next.level); lastPublished = next.level
        }
    }.onFailure { Log.w("NodeLLM", "Thermal governor update failed", it) }

    override fun close() {
        if (Build.VERSION.SDK_INT >= 29) runCatching { power.removeThermalStatusListener(listener) }
        timer.close(); runCatching { publish(ThermalBand.NORMAL.level) }
    }

    private companion object {
        const val POLL_SECONDS = 3L
        const val FORECAST_SECONDS = 10
        /** A runtime without the native entry point is logged once by the governor's own failure path, never fatal. */
        fun publishToNative(level: Int) { NativeRuntimeJni.nativeSetThermalBand(level) }
    }
}
