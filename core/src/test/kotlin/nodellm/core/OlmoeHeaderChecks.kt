package nodellm.core

import java.io.File
import java.nio.file.Files

/** OLMoE header from the phone: llama.cpp takes key/value widths from embedding / head_count when the keys are absent. */
fun main() {
    val mib = 1L shl 20
    val root = Files.createTempDirectory("olmoe-header-checks").toFile()
    try {
        val file = ScalarGgufFixture.write(File(root, "model-cd3e7ff9-5bc6-4418-829a-f487e183782b.gguf"), ScalarGgufFixture.olmoeHeader)
        val descriptor = ModelDescriptor.inspect(file)
        check(descriptor.architecture == "olmoe" && descriptor.layers == 16L && descriptor.keyDimensions == 128L &&
            descriptor.valueDimensions == 128L && descriptor.kvHeads == 16L) { "$descriptor" }
        // 16 layers x 16 KV heads x 128 x (K + V) x 2 bytes = 128 KiB per token; 2048 tokens = 256 MiB.
        check(descriptor.kvBytes(2048, KvCacheMode.F16) == 256L * mib) { "KV at 2048: ${descriptor.kvBytes(2048, KvCacheMode.F16)}" }
        // The phone's measured numbers: 2133.7 MiB available, 5.2 GB total, 3944815424-byte file. Weights stream from storage.
        // The fixture has no tensor table; the streamed layout is the golden one of the real file (StreamLayoutChecks).
        val onPhone = descriptor.copy(bytes = 3_944_815_424L, streamLayout = StreamLayout(142469120L, 244875264L, 302376960L, mixture = true))
        val available = (2133.7 * mib).toLong()
        check(ModelMemory.estimate(onPhone, 2048, available, true, KvCacheMode.F16, streamed = true).fit == "FITS_WITH_STREAMING")
        val plan = LoadPlanner.plan(onPhone, KvCacheMode.F16, available, 5_200_000_000L, null, true, 2048, false)
        check(plan.streamed && plan.notice == LoadPlanner.STREAMED_NOTICE && plan.context >= AutomaticLimits.MINIMUM_CONTEXT) { "$plan" }
        // Regression: the stale descriptor saved before the fix (no KV widths) is refused as an unknown layout.
        val stale = onPhone.copy(keyDimensions = null, valueDimensions = null, kvHeads = null)
        check(runCatching { LoadPlanner.plan(stale, KvCacheMode.F16, available, 5_200_000_000L, null, true, 2048, false) }
            .exceptionOrNull()?.message?.contains("Cannot check the RAM") == true) { "stale descriptor must stay refused until re-read" }
        println("OLMoE header checks passed: KV widths from embedding/head_count, streamed verdict at 2133.7 MiB, stale descriptor refused")
    } finally { root.deleteRecursively() }
}
