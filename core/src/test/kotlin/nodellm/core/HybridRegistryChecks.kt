package nodellm.core

import java.io.File

/** Regression (24 Nov): a stored hybrid record lost its recurrent layout (ModelDescriptor.hybrid is transient), so its KV was overstated. */
fun main() {
    val root = File.createTempFile("hybrid-registry", "").also { check(it.delete() && it.mkdirs()) }
    val weights = HybridGgufFixture.write(root, "model-00000000-0000-4000-8000-000000000003")
    val expected = ModelDescriptor.inspect(weights)
    check(expected.hybrid != null && expected.hybrid != HybridLayout.UNKNOWN) { "fixture layout: ${expected.hybrid}" }
    val record = LocalModel("00000000-0000-4000-8000-000000000004", weights.name, "Synthetic qwen35", weights.length(), "0".repeat(64),
        expected, 1L, descriptorVersion = ModelRegistry.DESCRIPTOR_VERSION)
    val saved = com.google.gson.Gson().toJson(listOf(record))
    File(root, "library.json").writeText(saved)
    check(!saved.contains("recurrentLayers")) { "the transient layout must not be persisted" }
    // The listed descriptor carries the header's layout again, so its KV is the hybrid one (6 attention layers + states), not all 24 layers.
    val listed = ModelRegistry(root).list().single().descriptor
    check(listed.hybrid == expected.hybrid && listed.kvBytes(4096) != null && listed.kvBytes(4096) == expected.kvBytes(4096)) { "$listed" }
    check(ModelRegistry(root).list().single().descriptor.hybrid == expected.hybrid) { "second listing" }
    // An unreadable header keeps the layout UNKNOWN: KV becomes unknown rather than an overstated or understated guess.
    weights.writeBytes(ByteArray(8))
    val broken = ModelRegistry(root).list().single().descriptor
    check(broken.hybrid == HybridLayout.UNKNOWN && broken.kvBytes(4096) == null) { "unreadable header: ${broken.hybrid}" }
    println("Hybrid registry checks passed: stored qwen35 records re-derive their recurrent layout; unreadable headers stay UNKNOWN")
}
