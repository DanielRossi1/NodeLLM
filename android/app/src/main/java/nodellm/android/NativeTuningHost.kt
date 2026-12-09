package nodellm.android

import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import nodellm.core.LoadStamp
import nodellm.core.ThermalPoll
import nodellm.core.ThermalReading
import nodellm.core.TuningGate
import nodellm.gateway.TuningHost

/** Thread tuning on the loaded native engine. The tuner runs as a queued control job, so no generation shares the context. */
class NativeTuningHost(private val backend: NativeBackend, private val context: Context, private val yielding: () -> Boolean,
                       private val stamp: LoadStamp) : TuningHost {
    private val poll = ThermalPoll()

    override fun setThreads(decode: Int, batch: Int) = synchronized(backend) {
        stamp.requireCurrent(backend.stamp())   // a reload may reuse the handle address: only the stamp proves it is the same engine
        check(backend.handle != 0L) { "No model is loaded" }
        NativeTuningJni.nativeSetThreads(backend.handle, decode, batch)
        backend.loadedThreads = decode; backend.loadedThreadsBatch = batch
    }

    /** An empty array means queued work asked for the engine during the run; the sweep stops and the result is not kept. */
    override fun bench(promptTokens: Int, decodeTokens: Int): DoubleArray = synchronized(backend) {
        stamp.requireCurrent(backend.stamp())
        check(backend.handle != 0L) { "No model is loaded" }
        // nativeBench creates the F16 context lazily: refuse before that allocation when RAM cannot hold it (KV + margin).
        val model = backend.loadedModel
        val kv = model?.contextSize?.let { model.descriptor?.kvBytes(it, backend.loadedKvCache) }
        if (!TuningGate.hasContextRoom(backend.contextAllocated(), availableRam(), kv)) throw IllegalStateException(TuningGate.NO_ROOM_FOR_CONTEXT)
        val values = BenchYieldWatch(yielding).during { NativeTuningJni.nativeBench(backend.handle, promptTokens, decodeTokens) }
        // The context exists now (created once, then reused by generation); a sweep that leaves too little RAM stops here.
        check(TuningGate.hasMargin(availableRam())) { TuningGate.LOW_MEMORY }
        values ?: DoubleArray(0)
    }

    private fun availableRam(): Long = android.app.ActivityManager.MemoryInfo()
        .also { context.getSystemService(android.app.ActivityManager::class.java).getMemoryInfo(it) }.availMem

    /** Polled at most every [nodellm.core.TuningThermal.POLL_MILLIS]; unsupported platform fields read as safe values. */
    override fun thermal(): ThermalReading = poll.read(SystemClock.elapsedRealtime()) {
        ThermalReading(status = thermalStatus(), headroom = thermalHeadroom(), cpuCelsius = cpuTemperatureC())
    }

    /** Hottest readable CPU sensor; null when the device exposes none to the app. */
    private fun cpuTemperatureC(): Double? = NodeTemperatures(context).snapshot(null)
        .filter { it["available"] == true && (it["name"] as? String).orEmpty().contains("cpu", ignoreCase = true) }
        .mapNotNull { (it["celsius"] as? Number)?.toDouble() }.maxOrNull()

    private fun powerManager(): PowerManager = context.getSystemService(PowerManager::class.java)

    /** PowerManager status, 0 (NONE) before API 29. */
    private fun thermalStatus(): Int = if (Build.VERSION.SDK_INT >= 29) powerManager().currentThermalStatus else 0

    /** Headroom over the next 10 s; NaN before API 30 or when the device does not report it. */
    private fun thermalHeadroom(): Double = if (Build.VERSION.SDK_INT >= 30) {
        runCatching { powerManager().getThermalHeadroom(HEADROOM_FORECAST_SECONDS).toDouble() }.getOrDefault(Double.NaN)
    } else Double.NaN

    private companion object { const val HEADROOM_FORECAST_SECONDS = 10 }
}
