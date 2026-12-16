package nodellm.android

import android.content.Context
import android.os.SystemClock
import android.util.Log
import java.util.Locale
import nodellm.core.LoadStamp
import nodellm.core.MemoryPressure
import nodellm.core.SweepWaitLog
import nodellm.core.ThermalPoll
import nodellm.core.ThermalReading
import nodellm.core.TuningGate
import nodellm.core.TuningThermal
import nodellm.gateway.TuningHost

/** Thread tuning on the loaded native engine. The tuner runs as a queued control job, so no generation shares the context. */
class NativeTuningHost(private val backend: NativeBackend, private val context: Context, private val yielding: () -> Boolean,
                       private val stamp: LoadStamp, private val pressure: MemoryPressure = MemoryPressure { memAvailable() }) : TuningHost {
    private val poll = ThermalPoll()
    private val sampler = ThermalSampler(context)
    /** Baseline sample of the run in progress (diagnostics only): set by [thermalFresh] before the run, read once by its end log. */
    private var benchStart: ThermalReading? = null
    /** Throttles the cool-down wait log, the same way the start wait is logged. */
    private val coolLog = SweepWaitLog()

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
        // The tuner never creates the inference context: generation allocates it, and a bench before that is refused.
        val allocated = backend.contextAllocated()
        Log.i(TAG, "Thread bench start: contextAllocated=$allocated ${memoryLine()}")
        if (!allocated) throw IllegalStateException(TuningGate.NO_ROOM_FOR_CONTEXT)
        // The memory watch counts only while this bench runs: its baseline is taken here, never during a load or warm-up.
        pressure.arm()
        val values = try {
            BenchYieldWatch(yielding).during { NativeTuningJni.nativeBench(backend.handle, promptTokens, decodeTokens) }
        } finally { pressure.disarm(); poll.clear() }   // the end sample below must be fresh, not a reading cached during the run
        // Same cached sample that the tuner's end check reads right after this returns, so the logged end is the decided one.
        val end = thermal()
        val start = benchStart.also { benchStart = null }
        Log.i(TAG, "Thread bench end: interrupted=${values == null} contextAllocated=${backend.contextAllocated()} ${memoryLine()} ${thermalLine(start, end)}")
        check(TuningGate.hasMargin(memAvailable() ?: -1L)) { TuningGate.LOW_MEMORY }
        values ?: DoubleArray(0)
    }

    /** Between candidates: sleeps one poll while the CPU is above the start limit; the wait is logged with the shared wait throttle. */
    override fun coolDown(cpuCelsius: Double, limitCelsius: Double, millis: Long) {
        if (coolLog.shouldLog(SystemClock.elapsedRealtime(), TuningGate.THERMAL_WAIT, periodic = true))
            Log.i(TAG, "Thread sweep waiting: ${TuningGate.THERMAL_WAIT} CPU ${format(cpuCelsius)} C above the ${format(limitCelsius)} C start limit")
        Thread.sleep(millis)
    }

    /** True once MemAvailable fell sharply during the sweep; the sampler that feeds [pressure] runs beside the sweep. */
    override fun memoryPressure(): Boolean = pressure.tripped

    private fun memoryLine(): String = "availMem=${availMem() shr 20} MiB MemAvailable=${(memAvailable() ?: -1L) shr 20} MiB"

    private fun availMem(): Long = android.app.ActivityManager.MemoryInfo()
        .also { context.getSystemService(android.app.ActivityManager::class.java).getMemoryInfo(it) }.availMem

    /** Polled at most every [nodellm.core.TuningThermal.POLL_MILLIS]; unsupported platform fields read as safe values. */
    override fun thermal(): ThermalReading = poll.read(SystemClock.elapsedRealtime()) { sampler.sample() }

    /** Baseline of a run: drops the cache first so the sample is taken now, from the same sensors as the end. */
    override fun thermalFresh(): ThermalReading {
        poll.clear()
        return thermal().also { benchStart = it }
    }

    /** Baseline, end and rise of one run in Celsius, with the end sensor; "unavailable" where a reading is missing. riseC is diagnostic only. */
    private fun thermalLine(start: ThermalReading?, end: ThermalReading): String {
        val rise = TuningThermal.rise(start?.cpuCelsius, end.cpuCelsius)
        return "thermal: startC=${format(TuningThermal.usable(start?.cpuCelsius))} endC=${format(TuningThermal.usable(end.cpuCelsius))} " +
            "riseC=${format(rise)} sensor=${end.cpuSensor ?: "unavailable"}"
    }

    private fun format(celsius: Double?): String = celsius?.let { String.format(Locale.ROOT, "%.1f", it) } ?: "unavailable"

    private companion object { const val TAG = "NodeLLM" }
}
