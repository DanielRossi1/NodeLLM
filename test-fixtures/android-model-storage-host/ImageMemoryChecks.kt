package nodellm.android

import java.io.File
import nodellm.core.ModelDescriptor
import nodellm.core.TensorSpan
import nodellm.gateway.ImageMemory

/**
 * Library RAM verdict of an image model at the default size of its family: enough RAM is a likely fit with the estimate shown,
 * too little RAM is insufficient, and the estimate is never a number the payload does not carry.
 */
fun main(args: Array<String>) {
    val root = File(args.single()).also { check(it.mkdir()) }
    val numbers = mapOf("context_length" to 4096L, "block_count" to 8L, "embedding_length" to 256L,
        "attention.head_count" to 4L, "attention.head_count_kv" to 2L)
    val diffusion = listOf("model.diffusion_model.input_blocks.0.weight", "cond_stage_model.transformer.weight", "first_stage_model.decoder.weight")
        .map { TensorSpan(it, 0, listOf(1024L)) }
    /** The library payload entry of one registered image model, judged with [freeMiB] of free RAM. */
    fun libraryVerdict(freeMiB: Long, name: String): Map<*, *> = NodeRuntime(File(root, name).also { check(it.mkdir()) }).use { node ->
        node.context.manager.available = freeMiB shl 20; node.context.manager.total = 16_000_000_000L
        val files = node.modelStorage.registry.directory.also { check(it.isDirectory || it.mkdirs()) }
        val file = File(files, "model-00000000-0000-4000-8000-0000000000e0.gguf").also { ContextGgufFixture.write(it, numbers, 1_000_000L, diffusion) }
        val model = node.modelStorage.registry.register(file, "Image")
        val library = AndroidModelRepository(node).library() as Map<*, *>
        (library["memory"] as Map<*, *>)[model.id] as Map<*, *>
    }
    val enough = libraryVerdict(4096, "enough")
    check(enough["fit"] == "LIKELY_FITS") { "Image model with enough RAM must be a likely fit: ${enough["fit"]}" }
    check(enough["basis"] == "ESTIMATE" && enough["imageWidth"] == 512 && enough["imageHeight"] == 512) { "The estimate names its size: $enough" }
    check(enough["estimatedRequiredBytes"] == ImageMemory.estimate(1_000_000L, "sd1", 512, 512)) { "The estimate is the image estimate at the SD1 default size" }
    check(enough["reason"] == null) { "A known family carries no reason" }
    println("Image memory enough-RAM checks passed: likely fit at the SD1 default size with the estimate shown")

    val short = libraryVerdict(512, "short")
    check(short["fit"] == "INSUFFICIENT") { "Image model with too little RAM must be insufficient: $short" }
    check(short["reason"] == null && short["basis"] == "ESTIMATE") { "A known family with too little RAM still shows its estimate: $short" }
    println("Image memory short-RAM checks passed: insufficient with too little free RAM")

    val probe = File(root, "probe.gguf").also { ContextGgufFixture.write(it, numbers, 1_000_000L, diffusion) }
    val sd1 = ModelDescriptor.inspect(probe)
    val sdxl = ImageModelMemory.assessment(sd1.copy(imageFamily = "sdxl"), 16L shl 30)
    check(sdxl["fit"] == "LIKELY_FITS" && sdxl["imageWidth"] == 1024 && sdxl["imageHeight"] == 1024) { "SDXL uses its 1024 default canvas: $sdxl" }
    val unknown = ImageModelMemory.assessment(sd1.copy(imageFamily = "future"), 16L shl 30)
    check(unknown["fit"] == "UNKNOWN" && unknown["estimatedRequiredBytes"] == null && unknown["imageWidth"] == null) { "An unknown family has no number: $unknown" }
    check((unknown["reason"] as? String)?.contains("future") == true) { "An unknown family says why: $unknown" }
    println("Image memory family checks passed: SDXL at 1024, unknown family UNKNOWN with a reason and no number")
}
