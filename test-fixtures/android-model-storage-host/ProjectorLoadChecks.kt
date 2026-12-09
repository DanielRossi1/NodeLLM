package nodellm.android

import java.io.File
import java.io.RandomAccessFile
import nodellm.core.*

/**
 * A model with an associated projector is planned with the projector and encoder charged as resident weights; a pair that does not
 * fit loads the text model alone and says so; a changed projector file is never attached; the master's explicit link is refused for
 * an incompatible file. Same phone numbers as AutomaticLoadChecks (5.2 GB phone, 1.9 GB free).
 */
fun main(args: Array<String>) {
    val root = File(args.single()).also { check(it.mkdir()) }
    val numbers = mapOf("context_length" to 131072L, "block_count" to 42L, "attention.head_count" to 16L, "attention.head_count_kv" to 2L,
        "attention.key_length" to 128L, "attention.value_length" to 128L, "embedding_length" to 2048L)
    val tensors = listOf(TensorSpan("token_embd.weight", 0, listOf(52_428_800L))) + (0 until 42).map { TensorSpan("blk.$it.attn_q.weight", 0, listOf(10_485_760L)) }
    fun clip(width: Int) = linkedMapOf<String, Any>("general.architecture" to "clip", "clip.has_vision_encoder" to true, "clip.vision.projection_dim" to width, "clip.projector_type" to "qwen3vl_merger")
    class Outcome(val loads: List<Pair<Boolean, Boolean>>, val context: Int?, val notice: String?, val nativeLoads: Int, val reason: String?)
    fun attempt(name: String, projectorMiB: Long?, width: Int = 2048, tamper: Boolean = false, available: Long = 1_916_092L * 1024, inspect: (NodeRuntime, LocalModel) -> Unit = { _, _ -> }): Outcome {
        NodeRuntime(File(root, name).also { check(it.mkdir()) }).use { node ->
            val directory = node.modelStorage.registry.directory.also { check(it.mkdir()) }
            val file = File(directory, "model-00000000-0000-4000-8000-000000000002.gguf")
            ContextGgufFixture.write(file, numbers, 1_561_318_368L, tensors)
            val model = node.modelStorage.registry.register(file, "Phone model")
            node.context.manager.available = available; node.context.manager.total = 5_200_000_000L; node.backend.acceptLoads = true
            node.modelStorage.savePreset(model.id, ModelPreset(contextSize = 2048, automatic = true, kvCache = KvCacheMode.Q4_0))
            if (projectorMiB != null) {
                val projectorFile = File(directory, "model-00000000-0000-4000-8000-000000000003.gguf")
                GgufTestFile.write(projectorFile, clip(width), emptyList()); RandomAccessFile(projectorFile, "rw").use { it.setLength(projectorMiB shl 20) }
                val projector = node.modelStorage.registry.register(projectorFile, "mmproj-fixture.gguf", repository = "fixture/repo", revision = "a".repeat(40))
                node.modelStorage.projectors.link(model, projector)
                if (tamper) RandomAccessFile(projectorFile, "rw").use { it.setLength((projectorMiB shl 20) + 4096) }
            }
            node.modelStorage.load(model.id)
            inspect(node, model)
            return Outcome(node.modelStorage.vision.loads.toList(), node.backend.loadedContext, node.modelStorage.loadNotice, node.backend.nativeLoads, node.modelStorage.vision.status?.reason)
        }
    }
    val failures = mutableListOf<String>()
    fun expect(ok: Boolean, message: String) { if (!ok) failures += message }
    val plain = attempt("plain", null)
    expect(plain.loads == listOf(false to false) && plain.reason == null, "a model without projector loads as before: ${plain.loads}")
    // The master's views: Vision state of the model, the RAM view with the projector, and the slider preview with the layout known.
    val fits = attempt("fits", 64) { node, model ->
        val admin = ProjectorAdmin(node, HubCatalog(HubHttp()))
        val view = admin.view(node.modelStorage.registry.list())[model.id] as Map<*, *>
        expect(view["state"] == "ASSOCIATED" && (view["projector"] as Map<*, *>)["sha256"] != null && (view["candidates"] as List<*>).size == 1, "vision view: $view")
        val estimate = ModelMemory.estimate(model.descriptor, 2048, 1_916_092L * 1024, true, KvCacheMode.Q4_0, totalBytes = 5_200_000_000L)
        val vision = admin.memory(model.id, estimate.assessment())["vision"] as Map<*, *>
        expect(vision["fit"] == "LIKELY_FITS" && vision["estimate"] == true && (vision["extraBytes"] as Long) > (64L shl 20), "vision memory: $vision")
        val slider = admin.slider(model) { d -> ContextChoice.table(d, KvFormat.symmetric(KvCacheMode.Q4_0), 1_916_092L * 1024, 5_200_000_000L, null, 600) }!!
        expect(slider["usable"] == true && slider["layoutKnown"] == true && slider["fits"] == true && (slider["maxContext"] as Int) >= 2048, "vision slider: $slider")
    }
    expect(fits.loads == listOf(true to true) && fits.nativeLoads == 1 && (fits.context ?: 0) >= 2048, "small pair planned and reserved: ${fits.loads} ${fits.context}")
    expect((fits.context ?: 0) <= (plain.context ?: 0), "the projector never gives more context than the text model alone: ${fits.context} > ${plain.context}")
    val tight = attempt("tight", 1500)
    expect(tight.loads == listOf(true to false) && tight.nativeLoads == 1 && tight.context != null && tight.reason?.contains("text-only") == true, "a pair that does not fit loads text-only with the reason: $tight")
    expect(tight.notice?.contains("text-only") == true, "the load notice carries the reason: ${tight.notice}")
    val changed = attempt("changed", 64, tamper = true)
    expect(changed.loads == listOf(true to false) && changed.reason?.contains("changed after it was approved") == true, "a modified projector file is not attached: ${changed.reason}")
    val mismatch = runCatching { attempt("mismatch", 64, width = 1024) }.exceptionOrNull()
    expect(mismatch is IllegalArgumentException && mismatch.message!!.contains("1024") && mismatch.message!!.contains("2048"), "an incompatible link is refused with both widths: $mismatch")
    println("plain=${plain.context} fits=${fits.context} tight=${tight.context} (${tight.reason})")
    check(failures.isEmpty()) { "Projector load regressions:\n${failures.joinToString("\n")}" }
    println("Projector load checks passed: reserve in the plan, text-only fallback with reason, changed file refused, mismatch refused")
}
