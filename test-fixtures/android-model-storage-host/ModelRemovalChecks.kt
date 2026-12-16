package nodellm.android

import java.io.File
import nodellm.gateway.NodeBusy

/**
 * Removal guards of the model library: a busy node, a load or import, an active download and the resident model refuse the
 * removal before any file changes; an allowed removal cleans the prompt-cache files while the model file still exists.
 */
fun main(args: Array<String>) {
    val root = File(args.single()).also { check(it.mkdir()) }
    val numbers = mapOf("context_length" to 4096L, "block_count" to 8L, "embedding_length" to 256L,
        "attention.head_count" to 4L, "attention.head_count_kv" to 2L)
    fun node(name: String) = NodeRuntime(File(root, name).also { check(it.mkdir()) }).also {
        it.context.manager.available = 4096L shl 20; it.context.manager.total = 16_000_000_000L; it.backend.acceptLoads = true
    }
    fun textModel(node: NodeRuntime, id: String) = node.modelStorage.registry.directory.also { check(it.isDirectory || it.mkdirs()) }.let { files ->
        val file = File(files, "model-00000000-0000-4000-8000-$id.gguf").also { ContextGgufFixture.write(it, numbers, 1_000_000L, emptyList()) }
        node.modelStorage.registry.register(file, "Text")
    }
    fun refused(action: () -> Unit): String {
        val failure = runCatching(action).exceptionOrNull()
        check(failure is IllegalStateException || failure is NodeBusy) { "removal must be refused, got ${failure?.javaClass?.name}" }
        return failure.message.orEmpty()
    }

    node("refused").use { node ->
        val model = textModel(node, "0000000000e1")
        val file = node.modelStorage.registry.file(model.id)
        for (state in listOf("LOADING", "IMPORTING")) {
            node.modelTask.state = state
            refused { node.modelStorage.remove(model.id, null) }
            check(file.isFile && node.modelStorage.registry.get(model.id) == model) { "a $state removal keeps the file and the record" }
            check(node.backend.prefix.removals.isEmpty()) { "a $state removal runs no prompt-cache cleanup" }
        }
        node.modelTask.state = "READY"
        for (downloadState in listOf("DOWNLOADING", "VERIFYING", "PAUSING", "CANCELLING")) {
            val message = refused { node.modelStorage.remove(model.id, downloadState) }
            check(message.contains("download")) { "the $downloadState refusal names the download: $message" }
            check(file.isFile && node.modelStorage.registry.get(model.id) == model) { "a $downloadState download keeps the file" }
            check(node.backend.prefix.removals.isEmpty()) { "a $downloadState refusal runs no prompt-cache cleanup" }
        }
        println("Model removal guard checks passed: LOADING, IMPORTING and active downloads refuse removal and keep the files")
    }
    node("allowed").use { node ->
        val model = textModel(node, "0000000000f1")
        val file = node.modelStorage.registry.file(model.id)
        node.modelStorage.remove(model.id, "PAUSED")
        check(node.backend.prefix.removals == listOf(file.name to true)) { "the prompt-cache cleanup runs once, before the model file is deleted: ${node.backend.prefix.removals}" }
        check(!file.exists() && node.modelStorage.registry.list().none { it.id == model.id }) { "an allowed removal deletes the file and the record" }
        println("Model removal checks passed: prompt-cache cleanup runs before the model file is deleted")
    }
}
