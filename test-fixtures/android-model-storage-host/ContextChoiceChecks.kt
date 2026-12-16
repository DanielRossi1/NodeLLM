package nodellm.android

import java.io.File
import nodellm.core.*

/**
 * The slider through the real repository and loader: the preview rows are the loader's plan, Load with a chosen window saves it as the
 * manual context and loads exactly that window (RAM or streamed as the preview said), and an out-of-range window is refused before any load.
 */
fun main(args: Array<String>) {
    val root = File(args.single()).also { check(it.mkdir()) }
    val numbers = mapOf("context_length" to 131072L, "block_count" to 42L, "attention.head_count" to 16L,
        "attention.head_count_kv" to 2L, "attention.key_length" to 128L, "attention.value_length" to 128L, "embedding_length" to 2048L)
    val tensors = listOf(TensorSpan("token_embd.weight", 0, listOf(52_428_800L))) + (0 until 42).map { TensorSpan("blk.$it.attn_q.weight", 0, listOf(10_485_760L)) }
    for ((name, available, total) in listOf(Triple("roomy", 4096L shl 20, 16_000_000_000L), Triple("tight", 1916092L * 1024 + (500L shl 20), 3_000_000_000L))) {
        NodeRuntime(File(root, name).also { check(it.mkdir()) }).use { node ->
            val files = node.modelStorage.registry.directory.also { check(it.mkdir()) }
            val file = File(files, "model-00000000-0000-4000-8000-000000000002.gguf")
            ContextGgufFixture.write(file, numbers, 1_561_318_368L, tensors)
            val record = node.modelStorage.registry.register(file, "Slider fixture")
            node.context.manager.available = available; node.context.manager.total = total
            node.backend.acceptLoads = true
            val repository = AndroidModelRepository(node)
            @Suppress("UNCHECKED_CAST") val choice = repository.contextChoice(record.id) as Map<String, Any?>
            @Suppress("UNCHECKED_CAST") val rows = choice["rows"] as List<ContextChoice.Row>
            check(choice["minimum"] == 2048 && (choice["maximum"] as Int) in 8192..131072 && rows.first().context == 2048 && rows.last().context == choice["maximum"]) { "$name range" }
            check(choice["fixedPromptEstimated"] == true && choice["loaded"] == false && rows.all { it.maximumTokens >= ContextChoice.MINIMUM_OUTPUT }) { "$name estimate flags" }
            val pick = rows.first { it.context == 8192 }
            check(pick.placement != ContextChoice.Placement.IMPOSSIBLE) { "$name: 8192 must run: $pick" }
            repository.chooseContext(record.id, 8192); node.modelStorage.load(record.id) // loadWithContext = chooseContext + the importer's load
            val saved = node.modelStorage.preset(record.id)
            check(!saved.automatic && saved.contextSize == 8192 && saved.generation.maximumTokens == ContextChoice.outputFor(8192, 1204)) { "$name preset $saved" }
            check(node.backend.loadedContext == 8192 && node.backend.loadedStreaming == (pick.placement == ContextChoice.Placement.STREAMED)) {
                "$name: loaded ${node.backend.loadedContext} streamed=${node.backend.loadedStreaming}, preview ${pick.placement}" }
            val before = node.backend.nativeLoads
            for (bad in listOf(1024, 131073)) check(runCatching { repository.chooseContext(record.id, bad) }.exceptionOrNull() is IllegalArgumentException && node.backend.nativeLoads == before) { "$name refuses $bad" }
            println("Context choice repository checks passed ($name): preview ${pick.placement}, loaded 8192 as previewed, manual preset saved, out-of-range refused")
        }
    }
    // Registered headers declaring a context below the engine minimum (or beyond Int range) stay listed instead of breaking library().
    NodeRuntime(File(root, "tiny").also { check(it.mkdir()) }).use { node ->
        val files = node.modelStorage.registry.directory.also { check(it.mkdir()) }
        val tiny = File(files, "model-00000000-0000-4000-8000-000000000003.gguf")
        ContextGgufFixture.write(tiny, numbers + ("context_length" to 64L), 8192L, listOf(TensorSpan("token_embd.weight", 0, listOf(1024L))))
        val huge = File(files, "model-00000000-0000-4000-8000-000000000004.gguf")
        ContextGgufFixture.write(huge, numbers + ("context_length" to 3_000_000_000L), 8192L, listOf(TensorSpan("token_embd.weight", 0, listOf(1024L))))
        val tinyRecord = node.modelStorage.registry.register(tiny, "Tiny context")
        val hugeRecord = node.modelStorage.registry.register(huge, "Huge context")
        @Suppress("UNCHECKED_CAST") val listing = AndroidModelRepository(node).library() as Map<String, Any?>
        @Suppress("UNCHECKED_CAST") val memory = listing["memory"] as Map<String, Any?>
        check(memory.containsKey(tinyRecord.id) && memory.containsKey(hugeRecord.id)) { "library() lists degenerate contexts: ${memory.keys}" }
        check(listing["lastChosen"] == null) { "no choice yet: lastChosen must be null" }
        node.remembered.remember(tinyRecord.fileName)
        check(AndroidModelRepository(node).library().let { (it as Map<*, *>)["lastChosen"] } == tinyRecord.id) { "lastChosen follows the remembered text model" }
        node.remembered.remember("model-00000000-0000-4000-8000-0000000000ff.gguf")
        check(AndroidModelRepository(node).library().let { (it as Map<*, *>)["lastChosen"] } == null) { "an unregistered remembered file is not offered" }
        println("Context choice repository checks passed (degenerate contexts listed, lastChosen)")
    }
}
