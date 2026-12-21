package nodellm.android

import android.os.Build
import android.util.Log
import android.os.SystemClock
import nodellm.core.*
import nodellm.gateway.TuningReport
import nodellm.gateway.TuningRunner
import nodellm.gateway.masterBusy
import nodellm.gateway.TuningOutcome
import nodellm.gateway.TuningState
import nodellm.gateway.SweepSlot
import java.io.File

/** Per-model thread tuning: stored results keyed by device and model, the sweep after a load, and the master's re-tune. */
class ThreadTuning(private val node: NodeRuntime) {
    private val cache = TuningCache(File(node.context.filesDir, "tuning"))
    private val runner by lazy { TuningRunner(node.engine, node.master, { NativeTuningHost(it as NativeBackend, node.context, node.engine::waiting, sweepStamp, sweepPressure) }, { node.cpuTopology }, cache) }
    private val lock = Any()
    private val startedAt = SystemClock.elapsedRealtime()
    /** The one running sweep and the model parked behind it; a failed start never leaves it claimed (see [SweepSlot]). */
    private val slot = SweepSlot()
    /** The engine instance the running sweep started on; every host call and the queued control job re-check it (see [LoadStamp]). */
    @Volatile private var sweepStamp = LoadStamp(null, 0L, 0L)
    /** MemAvailable watch of the running sweep; the host reads it between runs. */
    @Volatile private var sweepPressure = MemoryPressure { memAvailable() }
    /** Start poll of the running sweep: what holds it (free RAM, a hot phone) and its readings; null when it is not waiting. */
    @Volatile private var startPoll: StartPoll? = null
    private val thermalSampler = ThermalSampler(node.context)
    /** The last sweep outcome per model, kept in memory for the status page (its candidates explain a skipped sweep). */
    private val outcomes = mutableMapOf<String, TuningOutcome>()

    /** Stored decode and prompt counts for model [id] on this device; null when never measured or the key no longer matches. */
    fun tunedThreads(id: String): ThreadSettings? = entry(id)?.let { ThreadSettings(it.decode, it.batch) }

    /** Starts a sweep when automatic threads have no stored result. Returns at once; the sweep waits for an idle queue. */
    fun afterLoad(id: String) { if (entry(id) == null) start(id) }

    /** Master action: discards the stored result and measures again on the loaded model. */
    fun retune(id: String): Map<String, Any?> {
        TuningGate.retuneRefusal(node.modelStorage.activeId() == id && node.backend.models.isNotEmpty(), node.backend.loadedDevice)?.let { error(it) }
        cache.remove(keyOf(id)); start(id)
        return status(id)
    }

    fun status(id: String?): Map<String, Any?> {
        val entry = id?.let { entry(it) }
        val (measuring, last) = synchronized(lock) { (id != null && slot.holder() == id) to id?.let { outcomes[it] } }
        val waiting = startPoll?.takeIf { measuring }?.let { sweepWaitStatus(it, node.thermal.band.name) }
        val skippedReason = last?.takeIf { it.state == TuningState.KEPT }?.stopReason
        // The counts a kept sweep left in use: named in the status line as "kept N threads (reason)".
        val kept = last?.takeIf { entry == null && it.state == TuningState.KEPT && it.decode > 0 }?.let { mapOf("decode" to it.decode, "batch" to it.batch) }
        val attempt = last?.takeIf { entry == null }?.evidence?.map { mapOf("phase" to it.phase, "threads" to it.threads,
            "samples" to it.samples, "median" to it.median, "cv" to it.cv, "accepted" to it.accepted, "reason" to it.reason) }
        return mapOf("state" to when { measuring -> "measuring"; entry != null -> "tuned"; else -> "not-measured" }, "waiting" to waiting,
            "decode" to entry?.decode, "batch" to entry?.batch, "measuredAtMillis" to entry?.measuredAtMillis,
            "stopReason" to (entry?.stopReason ?: skippedReason), "kept" to kept, "lastAttempt" to attempt, "evidence" to entry?.evidence?.map { mapOf("phase" to it.phase, "threads" to it.threads,
                "median" to it.median, "p90" to it.p90, "cv" to it.cv, "accepted" to it.accepted, "reason" to it.reason) })
    }

    private fun entry(id: String): TuningEntry? = runCatching { cache.get(keyOf(id)) }.getOrNull()

    /**
     * Callers guarantee that model [id] is the one loaded in the backend; afterLoad runs before its preference is saved.
     * A load that arrives during another model's sweep is parked and measured after that sweep ends, if it is still loaded.
     */
    private fun start(id: String) {
        slot.claim(id) { launch(id) }
    }

    /**
     * Starts the sweep thread for [id]. Everything here runs inside the claim: if it throws, [SweepSlot.claim] releases the slot.
     * The thread starts its own memory sampler and releases the slot when it ends, so no sampler outlives a failed start.
     */
    private fun launch(id: String) {
        val key = keyOf(id); val decode = node.backend.loadedThreads; val batch = node.backend.loadedThreadsBatch
        val weightBytes = node.modelStorage.registry.get(id).bytes
        val stamp = node.backend.stamp(); sweepStamp = stamp
        val pressure = MemoryPressure { memAvailable() }.also { sweepPressure = it }
        val sampler = MemoryPressureSampler(pressure)
        Thread({
            try {
                sampler.start()
                Log.i(TAG, "Thread sweep started")
                val outcome = sweepOutcome(id, stamp, key, decode, batch, weightBytes)
                Log.i(TAG, TuningReport.resultLine(outcome))
                synchronized(lock) { outcomes[id] = outcome }
            } finally {
                sampler.stop()
                startPoll = null
                slot.release()?.let { next -> runCatching { if (entry(next) == null && node.modelStorage.activeId() == next) start(next) } }
            }
        }, "nodellm-tuning").apply { isDaemon = true; start() }
    }

    /** The sweep's outcome; an error keeps the counts in use and is logged with its reason, so every sweep ends with one result line. */
    private fun sweepOutcome(id: String, stamp: LoadStamp, key: String, decode: Int, batch: Int, weightBytes: Long): TuningOutcome =
        try {
            sweepWhenSafe(id, stamp, key, decode, batch, weightBytes)
        } catch (error: Exception) {
            Log.w(TAG, "Thread tuning did not finish: ${error.message}")
            TuningOutcome(TuningState.KEPT, decode, batch, emptyList(), TuningGate.stopReason(error))
        }

    /**
     * Waits while the start poll names a busy, fresh, hot or memory-short state; stops when another model is loaded, free RAM is
     * too low, or a thermal wait outlasts its cap. Each poll samples the phone once ([SweepStartPoll] keeps the memory and thermal state).
     */
    private fun sweepWhenSafe(id: String, stamp: LoadStamp, key: String, decode: Int, batch: Int, weightBytes: Long): TuningOutcome {
        val waitLog = SweepWaitLog()
        val start = SweepStartPoll()
        while (true) {
            if (node.backend.stamp() != stamp || node.modelStorage.activeId() != id)
                return TuningOutcome(TuningState.KEPT, decode, batch, emptyList(), TuningGate.MODEL_CHANGED)
            val now = SystemClock.elapsedRealtime()
            val poll = start.poll(now, now - startedAt, node.engine.waiting(), node.engine.masterBusy(), memAvailable() ?: -1L,
                memTotal() ?: -1L, warmingUp = node.prefixWarmup.inProgress(), contextAllocated = node.backend.contextAllocated(),
                sinceGenerationMillis = node.engine.millisSinceGenerationEnd(), loading = modelLoading(), thermal = thermalSampler.sample())
            startPoll = poll
            val reason = poll.blocker
            logWait(waitLog, now, poll)
            if (poll.stop != null) return TuningOutcome(TuningState.KEPT, decode, batch, emptyList(), poll.stop)
            if (reason == null) return runner.untilIdle(key, decode, batch, weightBytes, loadedKey = { loadedKeyIf(id, stamp) }, verify = { stamp.requireCurrent(node.backend.stamp()) })
            Thread.sleep(DEFER_MILLIS)
        }
    }

    /** Logs a poll's state once per change, and a memory wait again every 30 s; the line names the RAM hold and its numbers. */
    private fun logWait(waitLog: SweepWaitLog, now: Long, poll: StartPoll) {
        val reason = poll.blocker
        val memoryWait = reason == TuningGate.MEMORY_WAIT
        val state = if (reason == null) "running" else if (memoryWait) "$reason/${poll.memory.hold}" else reason
        if (!waitLog.shouldLog(now, state, periodic = memoryWait)) return
        val text = when {
            reason == null -> "Thread sweep running"
            memoryWait -> "Thread sweep waiting: $reason ${poll.memory.describe()}"
            else -> "Thread sweep waiting: $reason"
        }
        Log.i(TAG, text)
    }

    /** A load, import or model switch is running: the sweep waits for it, and its MemAvailable swings are not measured. */
    private fun modelLoading(): Boolean = node.modelTask.state in setOf("IMPORTING", "LOADING") || node.engine.switchingModel()

    /** The key of model [id] while it is still the loaded instance named by [stamp]; null once it was replaced or unloaded. */
    private fun loadedKeyIf(id: String, stamp: LoadStamp): String? =
        if (node.backend.stamp() == stamp && node.modelStorage.activeId() == id) runCatching { keyOf(id) }.getOrNull() else null

    /** Device, app build, model file, CPU variant and the pinned llama.cpp commit; any change makes a stored result unusable. */
    private fun keyOf(id: String): String {
        val model = node.modelStorage.registry.get(id)
        val identity = TuningIdentity(TuningIdentity.deviceFingerprint(deviceFields()), versionCode(), model.sha256, "cpu",
            CpuBackend.report["variant"]?.toString() ?: "unknown", LLAMA_PIN)
        return identity.key()
    }

    private fun deviceFields(): Map<String, String> = mapOf("fingerprint" to Build.FINGERPRINT, "model" to Build.MODEL,
        "soc" to (if (Build.VERSION.SDK_INT >= 31) Build.SOC_MODEL else "unknown"), "abis" to Build.SUPPORTED_ABIS.joinToString(","),
        "sdk" to Build.VERSION.SDK_INT.toString(),
        "layout" to node.cpuTopology.clusters.joinToString("+") { "${it.cores.size}@${it.maxFrequencyKHz}" })

    private fun versionCode(): Long {
        val info = node.context.packageManager.getPackageInfo(node.context.packageName, 0)
        @Suppress("DEPRECATION")
        return if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
    }

    companion object {
        /** Must match "commit" in .tools/manifest.json; bump it with the pin. */
        const val LLAMA_PIN = "8bb3cf0d216a5ae48360179f2931daf284be4d01"
        private const val DEFER_MILLIS = 5_000L
        private const val TAG = "NodeLLM"
    }
}
