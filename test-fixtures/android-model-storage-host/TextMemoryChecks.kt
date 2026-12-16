package nodellm.android

import java.io.File
import nodellm.core.*

/**
 * The text model to return to after an image model: the text memory survives an image load (which replaces the text model
 * and rewrites the last chosen model), an image model is never offered, and a removed text model is forgotten.
 */
fun main(args: Array<String>) {
    val root = File(args.single()).also { check(it.mkdir()) }
    val numbers = mapOf("context_length" to 4096L, "block_count" to 8L, "embedding_length" to 256L,
        "attention.head_count" to 4L, "attention.head_count_kv" to 2L)
    val diffusion = listOf("model.diffusion_model.input_blocks.0.weight", "cond_stage_model.transformer.weight", "first_stage_model.decoder.weight")
        .map { TensorSpan(it, 0, listOf(1024L)) }
    fun node(name: String) = NodeRuntime(File(root, name).also { check(it.mkdir()) }).also {
        it.context.manager.available = 4096L shl 20; it.context.manager.total = 16_000_000_000L; it.backend.acceptLoads = true
    }
    fun registerFixture(node: NodeRuntime, id: String, name: String, numbers: Map<String, Long>, tensors: List<TensorSpan>): LocalModel {
        val files = node.modelStorage.registry.directory.also { check(it.isDirectory || it.mkdirs()) }
        val file = File(files, "model-00000000-0000-4000-8000-$id.gguf").also { ContextGgufFixture.write(it, numbers, 1_000_000L, tensors) }
        return node.modelStorage.registry.register(file, name)
    }
    fun textModel(node: NodeRuntime, id: String, name: String) = registerFixture(node, id, name, numbers, emptyList())
    fun imageModel(node: NodeRuntime, id: String) = registerFixture(node, id, "Image", numbers, diffusion)
    fun lastChosen(node: NodeRuntime): Any? = (AndroidModelRepository(node).library() as Map<*, *>)["lastChosen"]

    // Text load (the real load path), then an image load (its selection step, which runs after the image engine loaded).
    node("roundtrip").use { node ->
        val text = textModel(node, "0000000000a1", "Text")
        val image = imageModel(node, "0000000000a2")
        check(image.descriptor.isImageModel && !text.descriptor.isImageModel) { "fixtures must differ in kind" }
        node.modelStorage.load(text.id)
        check(lastChosen(node) == text.id) { "text load is offered" }
        check(ModelSelection(node).store(image)) { "image selection stored" }
        check(node.remembered.fileName() == image.fileName) { "the last chosen model is the image (the earlier defect's trigger)" }
        check(lastChosen(node) == text.id) { "after text -> image, lastChosen is still the text model" }
        check(node.remembered.textFileName() == text.fileName) { "the text memory keeps the text model" }
        println("Text memory round trip passed: text -> image keeps the text model")
    }
    // Only image models were ever loaded: nothing text to return to.
    node("image-only").use { node ->
        val image = imageModel(node, "0000000000b1")
        check(ModelSelection(node).store(image))
        check(lastChosen(node) == null && node.remembered.textFileName() == null) { "image-only history offers no text model" }
        println("Text memory image-only checks passed: lastChosen is null")
    }
    // The text model is removed from the library: nothing remains to return to, even though an image model is still chosen.
    node("removed").use { node ->
        val text = textModel(node, "0000000000c1", "Text")
        val image = imageModel(node, "0000000000c2")
        node.modelStorage.load(text.id)
        check(ModelSelection(node).store(image))
        node.modelStorage.remove(text.id, null)
        check(lastChosen(node) == null && node.remembered.textFileName() == null) { "a removed text model is not offered" }
        println("Text memory removal checks passed: removed text model is forgotten")
    }
    // An image model is never returned, whichever key names it.
    node("never-image").use { node ->
        val image = imageModel(node, "0000000000d1")
        check(node.remembered.setText(image.fileName) && node.remembered.remember(image.fileName))
        node.preferences.values["model-file"] = image.fileName
        check(node.remembered.lastText(node.modelStorage.registry.list()) == null) { "an image model is not returned by any key" }
        check(lastChosen(node) == null) { "library() offers no text model for an image model" }
        println("Text memory image exclusion checks passed")
    }
}
