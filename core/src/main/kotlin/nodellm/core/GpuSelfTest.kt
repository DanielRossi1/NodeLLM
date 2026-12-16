package nodellm.core

import com.google.gson.Gson
import java.security.MessageDigest
import java.util.Locale

/** What the self-test result depends on: any change forces a new run (docs/inference-device.md). */
data class GpuSelfTestKey(val device: String, val driver: String, val fingerprint: String, val modelSha256: String, val build: String) {
    fun id(): String = MessageDigest.getInstance("SHA-256").digest(listOf(device, driver, fingerprint, modelSha256, build).joinToString("\u0000").toByteArray())
        .joinToString("") { "%02x".format(it) }
}

/** Persisted outcome. Speeds are tokens per second measured on this phone by the same run; [keyId] binds it to a [GpuSelfTestKey]. */
data class GpuSelfTestResult(val keyId: String, val passed: Boolean, val reason: String?, val cpuPrefillTps: Double = 0.0, val cpuDecodeTps: Double = 0.0,
                             val gpuPrefillTps: Double = 0.0, val gpuDecodeTps: Double = 0.0, val agreeingTokens: Int = 0, val decodeTokens: Int = 0,
                             val maxLogitDiff: Double = 0.0, val finishedAt: Long = 0L)

/** The native check as JSON: one greedy run per device, the first-step logits compared. */
class NativeSelfTest(val cpu: Side, val gpu: Side, val firstTopMatch: Boolean, val maxLogitDiff: Double, val agreeingTokens: Int, val decodeTokens: Int) {
    class Side(val prefillTps: Double = 0.0, val decodeTps: Double = 0.0, val error: String? = null)
    companion object { fun parse(json: String): NativeSelfTest = Gson().fromJson(json, NativeSelfTest::class.java) }
}

object GpuSelfTestVerdict {
    /** Largest first-step logit difference accepted between the devices; fp16 GPU arithmetic differs from the CPU's integer dot products. */
    const val MAX_LOGIT_DIFF = 2.0
    /** Share of the greedy tokens that must agree from the start of the answer. */
    const val MIN_AGREEMENT = 0.75

    fun judge(raw: NativeSelfTest, keyId: String, now: Long): GpuSelfTestResult {
        val failure = when {
            raw.cpu.error != null -> "the CPU reference run failed (${raw.cpu.error})"
            raw.gpu.error != null -> "the GPU run failed (${raw.gpu.error})"
            raw.decodeTokens <= 0 -> "the GPU decode produced no tokens to compare"
            !raw.firstTopMatch -> "the first token differs between CPU and GPU"
            raw.maxLogitDiff > MAX_LOGIT_DIFF -> "first-step logits differ by %.2f (limit %.1f)".format(Locale.ROOT, raw.maxLogitDiff, MAX_LOGIT_DIFF)
            raw.agreeingTokens < Math.ceil(raw.decodeTokens * MIN_AGREEMENT) -> "only ${raw.agreeingTokens} of ${raw.decodeTokens} greedy tokens agree"
            else -> null
        }
        return GpuSelfTestResult(keyId, failure == null, failure, raw.cpu.prefillTps, raw.cpu.decodeTps, raw.gpu.prefillTps, raw.gpu.decodeTps,
            raw.agreeingTokens, raw.decodeTokens, raw.maxLogitDiff, now)
    }

    fun failed(keyId: String, reason: String, now: Long) = GpuSelfTestResult(keyId, false, reason, finishedAt = now)
}

/**
 * Stores the latest result. A run records itself as running first; a record still marked running in a later process means
 * the driver or the app stopped during the run, and reads as a failure so the GPU stays off until the master repeats it.
 */
class GpuSelfTestStore(private val store: RememberedModel.Store) {
    private val gson = Gson()

    fun begin(keyId: String): Boolean = store.write(KEY, gson.toJson(Record(running = keyId)))
    fun finish(result: GpuSelfTestResult): Boolean = store.write(KEY, gson.toJson(Record(result = result)))

    /** The result for [keyId]; null when none exists for it. [inThisProcess] is true while this process runs the test. */
    fun current(keyId: String, inThisProcess: Boolean): GpuSelfTestResult? {
        val record = runCatching { gson.fromJson(store.read(KEY), Record::class.java) }.getOrNull() ?: return null
        if (record.running == keyId && !inThisProcess) return GpuSelfTestVerdict.failed(keyId, "the app stopped while the check was running", 0L)
        return record.result?.takeIf { it.keyId == keyId }
    }

    private class Record(val running: String? = null, val result: GpuSelfTestResult? = null)
    companion object { const val KEY = "gpu-self-test" }
}
