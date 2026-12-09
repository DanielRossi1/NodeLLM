package nodellm.core

/** Where the layers of a loaded model run. The master chooses it in Administration; GPU is offered only after the self-test passes. */
enum class InferenceDevice {
    CPU, GPU;

    companion object { fun parse(value: String?): InferenceDevice? = entries.firstOrNull { it.name.equals(value, ignoreCase = true) } }
}

/** What the native probe found on this phone; [reason] explains an unavailable GPU in words for the master. */
data class GpuProbe(val available: Boolean, val device: String = "", val driver: String = "", val memoryBytes: Long = 0, val reason: String? = null)

/** The device a load will use; [reason] is set when it is not the one the master selected. */
data class DeviceDecision(val device: InferenceDevice, val reason: String? = null)

/** The load itself: a GPU failure is reported and the same load runs again on the CPU, so a model never stays unloaded for want of the GPU. */
object DeviceLoad {
    /** [started]/[finished] bracket the GPU attempt (the crash marker); [failed] receives the reason. */
    fun run(decision: DeviceDecision, loadOn: (InferenceDevice) -> Unit, started: () -> Unit, finished: () -> Unit, failed: (String) -> Unit): DeviceDecision {
        var outcome = decision
        if (decision.device == InferenceDevice.GPU) {
            started()
            try { loadOn(InferenceDevice.GPU) } catch (error: Exception) {
                val reason = error.message ?: "unknown error"
                failed(reason); outcome = DeviceDecision(InferenceDevice.CPU, "The GPU load failed ($reason); the CPU is used.")
            } finally { finished() }
        }
        if (outcome.device == InferenceDevice.CPU) loadOn(InferenceDevice.CPU)
        return outcome
    }
}

object DeviceChoice {
    /** Why the GPU cannot be selected or used now, or null when the probe found it and the self-test passed for this phone, driver and model. */
    fun blocked(probe: GpuProbe, test: GpuSelfTestResult?, limit: String? = null): String? = when {
        !probe.available -> probe.reason ?: "The GPU backend is unavailable on this phone."
        limit != null -> limit
        test == null -> "Run the GPU self-test first: it has not been run for this model, driver and app build."
        !test.passed -> "The GPU self-test failed: ${test.reason ?: "no reason recorded"}."
        else -> null
    }

    /** The workloads the GPU path does not serve: [streaming] weights and a KV format other than F16. Null when the load fits the GPU path. */
    fun limit(streaming: Boolean, kv: KvCacheMode): String? = limit(streaming, KvFormat.symmetric(kv))

    /** Same limit for an asymmetric K/V format: GPU inference needs both halves in F16. */
    fun limit(streaming: Boolean, kv: KvFormat): String? = when {
        streaming -> "GPU inference needs resident weights; storage streaming runs on the CPU."
        kv != KvFormat.F16 -> "GPU inference needs the F16 KV cache; this load uses ${kv.label}."
        else -> null
    }

    /** The CPU is always a valid answer; the GPU only when [blocked] is null. */
    fun decide(selected: InferenceDevice, probe: GpuProbe, test: GpuSelfTestResult?, limit: String? = null): DeviceDecision {
        if (selected == InferenceDevice.CPU) return DeviceDecision(InferenceDevice.CPU)
        return blocked(probe, test, limit)?.let { DeviceDecision(InferenceDevice.CPU, it) } ?: DeviceDecision(InferenceDevice.GPU)
    }
}
