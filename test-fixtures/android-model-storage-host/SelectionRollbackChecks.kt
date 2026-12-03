package nodellm.android

import java.io.File
import nodellm.core.*

/**
 * A load whose choice cannot be stored is undone: the previous model is loaded again and the stored choice follows it;
 * with no previous model, nothing stays loaded and nothing is chosen. Regression: the new file stayed in the preferences.
 */
fun main(args: Array<String>) {
    val root = File(args.single()).also { check(it.mkdir()) }
    val failures = mutableListOf<String>()
    fun expect(ok: Boolean, message: String) { if (!ok) failures += message }
    val numbers = mapOf("context_length" to 4096L, "block_count" to 2L, "attention.head_count" to 4L, "attention.head_count_kv" to 1L,
        "attention.key_length" to 64L, "attention.value_length" to 64L, "embedding_length" to 256L)
    fun node(name: String): NodeRuntime {
        val node = NodeRuntime(File(root, name).also { check(it.mkdir()) })
        node.context.manager.available = 4096L shl 20
        node.backend.acceptLoads = true
        return node
    }
    /** Registers a fixture model named [uuid] in [node]'s library. */
    fun register(node: NodeRuntime, uuid: String, name: String): LocalModel {
        val files = node.modelStorage.registry.directory.also { it.mkdirs() }
        val file = File(files, "model-$uuid.gguf")
        ContextGgufFixture.write(file, numbers, 1_000_000L)
        return node.modelStorage.registry.register(file, name)
    }

    // A previous model is loaded and chosen; the next choice's stored memory is refused.
    node("previous").let { node -> node.use {
        val first = register(node, "00000000-0000-4000-8000-000000000011", "First")
        val second = register(node, "00000000-0000-4000-8000-000000000012", "Second")
        node.modelStorage.load(first.id)
        expect(node.backend.parallelRequested == 1, "a load applies the default of one parallel request")
        node.preferences.values["parallel-requests"] = 9 // out of range: read back clamped to the maximum
        node.preferences.refusedRememberedWrites = 1
        val message = runCatching { node.modelStorage.load(second.id) }.exceptionOrNull()?.message.orEmpty()
        expect(message.contains("previous model was restored"), "message after refused save: $message")
        expect(node.backend.loadedFile?.name == first.fileName, "previous model not loaded again: ${node.backend.loadedFile}")
        expect(node.backend.parallelRequested == nodellm.core.ParallelSlots.MAXIMUM, "every load asks for the saved parallel requests")
        expect(node.preferences.getString("model-file", null) == first.fileName, "stored choice still names the failed model")
        expect(node.preferences.getString("model-name", null) == first.displayName, "stored name still names the failed model")
        expect(node.remembered.fileName() == first.fileName, "remembered model still names the failed model")
    } }

    // Nothing was loaded before: the refused choice leaves no model loaded and no stored choice.
    node("none").let { node -> node.use {
        val only = register(node, "00000000-0000-4000-8000-000000000013", "Only")
        node.preferences.refusedRememberedWrites = 1
        val message = runCatching { node.modelStorage.load(only.id) }.exceptionOrNull()?.message.orEmpty()
        expect(message.contains("no model is loaded"), "message without previous model: $message")
        expect(node.backend.closes >= 1, "the failed model stayed resident")
        expect(node.preferences.getString("model-file", null) == null, "stored choice kept without a loaded model")
        expect(node.remembered.fileName() == null, "remembered model kept without a loaded model")
    } }

    val report = "Selection rollback checks: a refused choice restores the previous model and choice, or leaves none"
    check(failures.isEmpty()) { "Selection rollback regressions:\n${failures.joinToString("\n")}" }
    println(report)
}
