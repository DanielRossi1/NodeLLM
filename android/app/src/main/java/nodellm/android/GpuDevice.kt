package nodellm.android

import android.os.Build
import nodellm.core.*

/**
 * The master's inference-device choice: CPU, or GPU once the on-device self-test passed for this phone, driver, app build and
 * model (docs/inference-device.md). Every refusal and fallback keeps the CPU and states why.
 */
class GpuDevice(private val node: NodeRuntime) {
    private val store = GpuSelfTestStore(PreferenceStore(node.preferences))
    @Volatile var running = false; private set
    /** A GPU load that never finished in the previous process: its model is held back until the master repeats the check. */
    private var staleLoad: String? = node.preferences.getString(LOADING, null)
    @Volatile var active = InferenceDevice.CPU; private set
    /** Why the loaded model runs on another device than the selected one; null when it matches. */
    @Volatile var fallbackReason: String? = null; private set

    fun selected() = InferenceDeviceSetting.read(node.preferences)
    fun probe() = GpuBackend.probe(node.context, node.preferences)
    private fun now() = System.currentTimeMillis()

    private fun key(sha256: String): GpuSelfTestKey {
        val probe = probe()
        val build = node.context.packageManager.getPackageInfo(node.context.packageName, 0).lastUpdateTime.toString()
        return GpuSelfTestKey(probe.device, probe.driver, Build.FINGERPRINT, sha256, build)
    }

    fun result(sha256: String?): GpuSelfTestResult? {
        sha256 ?: return null
        val id = key(sha256).id()
        if (staleLoad == sha256) {
            store.finish(GpuSelfTestVerdict.failed(id, "the app stopped while the GPU was loading this model", now()))
            staleLoad = null; node.preferences.edit().remove(LOADING).commit()
        }
        return store.current(id, running)
    }

    fun limit(preset: ModelPreset, kv: KvFormat, streamed: Boolean) = DeviceChoice.limit(streamed || preset.streaming, kv)

    /** Device for a load of the model with [sha256]; the driver is not touched while the CPU is selected. */
    fun decide(sha256: String, limit: String?): DeviceDecision =
        if (selected() == InferenceDevice.CPU) DeviceDecision(InferenceDevice.CPU) else DeviceChoice.decide(InferenceDevice.GPU, probe(), result(sha256), limit)

    /** A GPU load is in progress; a crash leaves the record behind and the next start keeps the GPU off for that model. */
    private fun loadStarted(sha256: String) { node.preferences.edit().putString(LOADING, sha256).commit() }
    private fun loadFinished() { node.preferences.edit().remove(LOADING).commit() }
    /** A GPU load that raised: the check no longer holds for this build, so later loads use the CPU until it is repeated. */
    private fun loadFailed(sha256: String, reason: String) { store.finish(GpuSelfTestVerdict.failed(key(sha256).id(), "the GPU load failed ($reason)", now())) }
    private fun loaded(decision: DeviceDecision) {
        active = decision.device; fallbackReason = decision.reason
        android.util.Log.i("NodeLLM", "inference device ${decision.device}${decision.reason?.let { ": $it" } ?: ""}")
    }

    /** Loads on the decided device with [loadOn]; a GPU failure is recorded and the same load runs again on the CPU. */
    fun load(sha256: String, limit: String?, loadOn: (InferenceDevice) -> Unit): DeviceDecision {
        // A crash in the driver leaves the started record: the next start keeps the GPU off for this model.
        val decision = DeviceLoad.run(decide(sha256, limit), loadOn, { loadStarted(sha256) }, ::loadFinished) { reason ->
            android.util.Log.w("NodeLLM", "GPU load failed, loading on the CPU: $reason"); loadFailed(sha256, reason)
        }
        loaded(decision)
        return decision
    }

    fun select(device: InferenceDevice) {
        if (device == InferenceDevice.GPU) {
            val record = node.modelStorage.activeRecord() ?: throw IllegalStateException("Load a model first: the GPU check runs on it.")
            val preset = node.modelStorage.preset(record.id)
            DeviceChoice.blocked(probe(), result(record.sha256), limit(preset, preset.kvFormat, preset.streaming))?.let { throw IllegalStateException(it) }
        }
        InferenceDeviceSetting.save(node.preferences, device)
    }

    /** Unloads the model, times and compares both devices on it, stores the verdict and reloads the model. Runs inside a model task. */
    fun selfTest(): String {
        val record = node.modelStorage.activeRecord() ?: throw IllegalStateException("Load a model first: the GPU check runs on it.")
        val probe = probe()
        check(probe.available) { probe.reason ?: "The GPU is unavailable." }
        val file = node.modelStorage.registry.file(record.id)
        val threads = node.modelStorage.threadsOf(record.id, node.modelStorage.preset(record.id)).decode
        val id = key(record.sha256).id()
        val wasLoaded = node.backend.models.isNotEmpty()
        lateinit var result: GpuSelfTestResult
        try { node.engine.reconfigure {
            node.backend.close()
            val available = node.modelStorage.availableRam()
            check(file.length() * 10 <= available * 6) { "Not enough free memory for the check: the model needs ${file.length() shr 20} MiB of ${available shr 20} MiB free (limit 60%)." }
            check(store.begin(id)) { "Could not record the GPU check." }
            running = true
            result = try { GpuSelfTestVerdict.judge(NativeSelfTest.parse(GpuSelfTestNative.nativeRun(file.absolutePath.toByteArray(), threads, PROMPT_TOKENS, DECODE_TOKENS)), id, now()) }
            catch (error: Exception) { GpuSelfTestVerdict.failed(id, error.message ?: "native error", now()) }
            finally { running = false }
        }; store.finish(result) } finally { if (wasLoaded) runCatching { node.modelStorage.restore() } } // the model comes back whatever the outcome
        return if (result.passed) "GPU check passed: decode %.1f tokens/s on the GPU, %.1f on the CPU.".format(java.util.Locale.ROOT, result.gpuDecodeTps, result.cpuDecodeTps)
        else "GPU check failed: ${result.reason}. The CPU stays in use."
    }

    private companion object { const val LOADING = "gpu-load-running"; const val PROMPT_TOKENS = 200; const val DECODE_TOKENS = 32 }
}
