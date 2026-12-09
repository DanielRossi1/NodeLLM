package nodellm.android

import android.os.Build
import android.util.Log
import android.os.SystemClock
import nodellm.core.*
import nodellm.gateway.TuningRunner
import nodellm.gateway.masterBusy
import nodellm.gateway.TuningOutcome
import nodellm.gateway.TuningState
import java.io.File

/** Per-model thread tuning: stored results keyed by device and model, the sweep after a load, and the master's re-tune. */
class ThreadTuning(private val node: NodeRuntime) {
    private val cache = TuningCache(File(node.context.filesDir, "tuning"))
    private val runner by lazy { TuningRunner(node.engine, node.master, { NativeTuningHost(it as NativeBackend, node.context, node.engine::waiting, sweepStamp) }, { node.cpuTopology }, cache) }
    private val lock = Any()
    private val startedAt = SystemClock.elapsedRealtime()
    private var sweeping: String? = null
    /** The engine instance the running sweep started on; every host call and the queued control job re-check it (see [LoadStamp]). */
    @Volatile private var sweepStamp = LoadStamp(null, 0L, 0L)
    /** A load that arrived during another model's sweep: measured after that sweep ends, if it is still the loaded model. */
    private var pending: String? = null
    /** The last sweep outcome per model, kept in memory for the status page (its candidates explain a skipped sweep). */
    private val outcomes = mutableMapOf<String, TuningOutcome>()

    /** Stored decode and prompt counts for model [id] on this device; null when never measured or the key no longer matches. */
    fun tunedThreads(id: String): ThreadSettings? = entry(id)?.let { ThreadSettings(it.decode, it.batch) }

    /** Starts a sweep when automatic threads have no stored result. Returns at once; the sweep waits for an idle queue. */
    fun afterLoad(id: String) { if (entry(id) == null) start(id) }

    /** Master action: discards the stored result and measures again on the loaded model. */
    fun retune(id: String): Map<String, Any?> {
        check(node.modelStorage.activeId() == id && node.backend.models.isNotEmpty()) { "Load the model before tuning its threads." }
        cache.remove(keyOf(id)); start(id)
        return status(id)
    }

    fun status(id: String?): Map<String, Any?> {
        val entry = id?.let { entry(it) }
        val (measuring, last) = synchronized(lock) { (id != null && sweeping == id) to id?.let { outcomes[it] } }
        val skippedReason = last?.takeIf { it.state == TuningState.KEPT }?.stopReason
        val attempt = last?.takeIf { entry == null }?.evidence?.map { mapOf("phase" to it.phase, "threads" to it.threads,
            "samples" to it.samples, "median" to it.median, "cv" to it.cv, "accepted" to it.accepted, "reason" to it.reason) }
        return mapOf("state" to when { measuring -> "measuring"; entry != null -> "tuned"; else -> "not-measured" },
            "decode" to entry?.decode, "batch" to entry?.batch, "measuredAtMillis" to entry?.measuredAtMillis,
            "stopReason" to (entry?.stopReason ?: skippedReason), "lastAttempt" to attempt, "evidence" to entry?.evidence?.map { mapOf("phase" to it.phase, "threads" to it.threads,
                "median" to it.median, "p90" to it.p90, "cv" to it.cv, "accepted" to it.accepted, "reason" to it.reason) })
    }

    private fun entry(id: String): TuningEntry? = runCatching { cache.get(keyOf(id)) }.getOrNull()

    /** Callers guarantee that model [id] is the one loaded in the backend; afterLoad runs before its preference is saved. */
    private fun start(id: String) {
        synchronized(lock) { if (sweeping != null) { pending = id; return }; sweeping = id }
        val key = keyOf(id); val decode = node.backend.loadedThreads; val batch = node.backend.loadedThreadsBatch
        val weightBytes = node.modelStorage.registry.get(id).bytes
        val stamp = node.backend.stamp(); sweepStamp = stamp
        Thread({
            try {
                val outcome = sweepWhenSafe(id, stamp, key, decode, batch, weightBytes)
                synchronized(lock) { outcomes[id] = outcome }
            } catch (error: Exception) {
                Log.w("NodeLLM", "Thread tuning did not finish: ${error.message}")
                synchronized(lock) { outcomes[id] = TuningOutcome(TuningState.KEPT, 0, 0, emptyList(), TuningGate.stopReason(error)) }
            } finally {
                val next = synchronized(lock) { sweeping = null; pending.also { pending = null } }
                next?.let { runCatching { if (entry(it) == null && node.modelStorage.activeId() == it) start(it) } }
            }
        }, "nodellm-tuning").apply { isDaemon = true; start() }
    }

    /** Waits while the gate names a busy or fresh state; stops when another model is loaded or free RAM is too low. */
    private fun sweepWhenSafe(id: String, stamp: LoadStamp, key: String, decode: Int, batch: Int, weightBytes: Long): TuningOutcome {
        while (true) {
            if (node.backend.stamp() != stamp || node.modelStorage.activeId() != id)
                return TuningOutcome(TuningState.KEPT, decode, batch, emptyList(), TuningGate.MODEL_CHANGED)
            val reason = TuningGate.blocker(SystemClock.elapsedRealtime() - startedAt, node.engine.waiting(), node.engine.masterBusy(),
                node.modelStorage.availableRam(), warmingUp = node.prefixWarmup.inProgress())
            when (reason) {
                null -> return runner.untilIdle(key, decode, batch, weightBytes, loadedKey = { loadedKeyIf(id, stamp) }, verify = { stamp.requireCurrent(node.backend.stamp()) })
                TuningGate.LOW_MEMORY -> return TuningOutcome(TuningState.KEPT, decode, batch, emptyList(), reason)
                else -> Thread.sleep(DEFER_MILLIS)
            }
        }
    }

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
    }
}
