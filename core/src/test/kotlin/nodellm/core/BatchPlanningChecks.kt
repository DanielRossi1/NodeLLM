package nodellm.core

fun main() {
    // Automatic values keep the sizes used before the setting existed; the physical batch follows the logical one.
    check(BatchPlanning.resolve(0, 0, streaming = false) == BatchSettings(256, 256)) { "resident automatic" }
    check(BatchPlanning.resolve(0, 0, streaming = true) == BatchSettings(512, 512)) { "streaming automatic" }
    // Explicit values are used as saved; the micro-batch may be smaller than the batch but never larger.
    check(BatchPlanning.resolve(1024, 0, streaming = false) == BatchSettings(1024, 1024))
    check(BatchPlanning.resolve(512, 128, streaming = true) == BatchSettings(512, 128))
    check(BatchPlanning.resolve(32, 32, streaming = false) == BatchSettings(32, 32) && BatchPlanning.resolve(2048, 2048, false) == BatchSettings(2048, 2048))
    check(BatchPlanning.resolve(0, 128, streaming = false) == BatchSettings(256, 128)) { "micro explicit, batch automatic" }
    // Out-of-range or inverted sizes are refused before any native allocation.
    for ((batch, micro) in listOf(31 to 0, 2049 to 0, -1 to 0, 0 to 31, 0 to 2049, 256 to 512, 0 to 513, 64 to 128)) {
        check(runCatching { BatchPlanning.resolve(batch, micro, streaming = false) }.isFailure) { "rejects batch=$batch micro=$micro" }
    }
    // Presets validate the same rule and keep legacy JSON (no fields) on automatic values.
    check(runCatching { ModelPreset(batchSize = 31).validate() }.isFailure && runCatching { ModelPreset(microBatchSize = 2049).validate() }.isFailure)
    check(runCatching { ModelPreset(batchSize = 128, microBatchSize = 256).validate() }.isFailure)
    check(runCatching { ModelPreset(batchSize = 512, microBatchSize = 512, streaming = true).validate() }.isSuccess)
    val legacy = com.google.gson.Gson().fromJson("""{"contextSize":2048,"threads":4,"systemPrompt":"","generation":{"maximumTokens":512}}""", ModelPreset::class.java)
    check(legacy.batchSize == 0 && legacy.microBatchSize == 0 && BatchPlanning.resolve(legacy.batchSize, legacy.microBatchSize, legacy.streaming) == BatchSettings(256, 256))
    // Regression: a resident-saved automatic preset that the planner streams must get the streamed batch (512), not 256.
    val automaticResident = ModelPreset(automatic = true)
    check(automaticResident.batchFor(streamedLoad = false) == BatchSettings(256, 256)) { "resident plan keeps 256" }
    check(automaticResident.batchFor(streamedLoad = true) == BatchSettings(512, 512)) { "planner-streamed load uses 512" }
    // An explicit preset value is kept whatever the planned mode is.
    check(ModelPreset(batchSize = 256, microBatchSize = 256).batchFor(streamedLoad = true) == BatchSettings(256, 256)) { "explicit 256 kept when streamed" }
    println("Batch planning passed: automatic 256/512, explicit bounds, micro-batch not above batch, preset validation, legacy presets and planned-mode batch")
}
