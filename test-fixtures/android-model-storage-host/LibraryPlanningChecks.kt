package nodellm.android

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import nodellm.core.*

/**
 * Library listing and storage rules fixed together:
 *  - one free-RAM source (MemAvailable, the platform figure only as a fallback) behind every planner and the listing;
 *  - an Automatic model's row verdict is judged at the window the load planner would choose, not at a fixed seed;
 *  - the listing reads the registry a constant number of times however many models it holds;
 *  - a speech model already loaded is not subtracted from the planning RAM again, a pinned one that is not loaded yet is;
 *  - removing the selected speech model releases (or is refused by) the engine; unload clears the load warning.
 */
fun main(args: Array<String>) {
    val root = File(args.single()).also { check(it.mkdir()) }
    val mib = 1L shl 20
    val numbers = mapOf("context_length" to 32768L, "block_count" to 8L, "embedding_length" to 256L, "attention.head_count" to 4L,
        "attention.head_count_kv" to 2L, "attention.key_length" to 64L, "attention.value_length" to 64L)
    class CountingRegistry(directory: File) : ModelRegistry(directory) {
        var lists = 0
        override fun list(): List<LocalModel> { lists++; return super.list() }
    }
    fun ggml(): ByteArray {
        val buffer = ByteBuffer.allocate(48).order(ByteOrder.LITTLE_ENDIAN)
        buffer.putInt(SpeechModelHeader.MAGIC)
        listOf(51865, 1500, 384, 6, 4, 448, 384, 6, 4, 80, 1).forEach { buffer.putInt(it) }
        return buffer.array()
    }
    fun node(name: String, proc: () -> Long? = { null }, registry: ((File) -> ModelRegistry)? = null) =
        NodeRuntime(File(root, name).also { check(it.mkdir()) }, registry ?: { ModelRegistry(it) }, proc).also {
            it.context.manager.available = 4096L * mib; it.context.manager.total = 16_000_000_000L; it.backend.acceptLoads = true
        }
    fun textModel(node: NodeRuntime, index: Int): LocalModel {
        val files = node.modelStorage.registry.directory.also { check(it.isDirectory || it.mkdirs()) }
        val file = File(files, "model-00000000-0000-4000-8000-%012d.gguf".format(index)).also { ContextGgufFixture.write(it, numbers, 8L * mib, emptyList()) }
        return node.modelStorage.registry.register(file, "Text $index")
    }
    fun speechModel(node: NodeRuntime, index: Int): LocalModel {
        val files = node.modelStorage.registry.directory.also { check(it.isDirectory || it.mkdirs()) }
        val file = File(files, "model-00000000-0000-4000-8000-%012d.bin".format(index)).apply { writeBytes(ggml() + ByteArray(4096)) }
        return node.modelStorage.registry.register(file, "ggml-tiny")
    }
    @Suppress("UNCHECKED_CAST") fun rows(library: Map<String, Any?>) = library["memory"] as Map<String, Map<String, Any?>>

    // One RAM source: MemAvailable when readable, the platform figure otherwise; the listing, the planners and the log use the same reading.
    node("ram-source", proc = { 3000L * mib }).use { node ->
        val repository = AndroidModelRepository(node)
        check(node.modelStorage.availableRam() == 3000L * mib) { "availableRam is MemAvailable: ${node.modelStorage.availableRam()}" }
        check(node.modelStorage.planningRam() == 3000L * mib) { "planningRam derives from the same reading" }
        check(repository.library()["ramAvailableBytes"] == 3000L * mib) { "the listing reports the planning reading, not the platform figure" }
        val line = node.modelStorage.ramSources()
        check("MemAvailable=3000 MiB" in line && "platform=4096 MiB" in line && "source=MemAvailable" in line) { "both readings are logged: $line" }
    }
    node("ram-fallback").use { node ->
        check(node.modelStorage.availableRam() == 4096L * mib) { "MemAvailable unreadable: the platform figure" }
        check("source=platform" in node.modelStorage.ramSources() && "unreadable" in node.modelStorage.ramSources()) { node.modelStorage.ramSources() }
        check(AndroidModelRepository(node).library()["ramAvailableBytes"] == 4096L * mib)
    }

    // An Automatic model that is not loaded is judged at the planner's window (the one Load would take), never the seed min(2048, context).
    node("automatic-row").use { node ->
        val model = textModel(node, 1)
        val repository = AndroidModelRepository(node)
        check(node.modelStorage.preset(model.id).automatic) { "a new model is Automatic" }
        val row = rows(repository.library())[model.id]!!
        @Suppress("UNCHECKED_CAST") val planned = ((repository.memory(model.id, 2048, KvFormat.F16) as Map<String, Any?>)["automatic"] as Map<String, Any?>)["contextSize"] as Int
        check(planned > 2048) { "this fixture must plan beyond the seed window: $planned" }
        check(row["contextSize"] == planned) { "row context ${row["contextSize"]} must be the planner's $planned, not the seed" }
    }

    // The listing reads the registry the same number of times for 2 and for 10 models.
    fun listsFor(count: Int): Int {
        var counting: CountingRegistry? = null
        node("count-$count", registry = { CountingRegistry(it).also { registry -> counting = registry } }).use { node ->
            repeat(count) { textModel(node, 100 + it) }
            val repository = AndroidModelRepository(node)
            counting!!.lists = 0
            check(rows(repository.library()).size == count)
            return counting!!.lists
        }
    }
    val small = listsFor(2); val large = listsFor(10)
    check(small == large) { "registry reads per listing must not grow with the library: 2 models $small reads, 10 models $large reads" }

    // Speech reserve: a loaded engine is already out of the measured free RAM; a pinned one that is not loaded yet is subtracted.
    node("speech-reserve").use { node ->
        val repository = AndroidModelRepository(node)
        val record = speechModel(node, 200)
        repository.selectSpeech(record.id)
        val estimate = SpeechModelMemory.estimateBytes(node.modelStorage.activeSpeech().current(), node.modelStorage.registry.list())!!
        check(node.modelStorage.speechPlanningReserve() == 0L && node.modelStorage.planningRam() == node.modelStorage.availableRam()) { "on demand reserves nothing" }
        val pin = node.speechEngine.pin()
        check(node.modelStorage.speechPlanningReserve() == estimate && node.modelStorage.planningRam() == node.modelStorage.availableRam() - estimate) { "pinned, not loaded: reserved" }
        node.speechEngine.acquire()
        check(node.speechEngine.residency().loaded && node.modelStorage.speechPlanningReserve() == 0L) { "loaded: not subtracted a second time" }
        check(node.modelStorage.planningRam() == node.modelStorage.availableRam()) { "planning RAM equals the measured RAM while the engine is resident" }
        pin.close()
    }

    // Removing the selected speech model: refused while pinned, the engine is closed before the file is deleted otherwise.
    node("speech-removal").use { node ->
        val repository = AndroidModelRepository(node)
        val selected = speechModel(node, 300); val other = speechModel(node, 301)
        repository.selectSpeech(selected.id)
        node.speechEngine.acquire()
        val pin = node.speechEngine.pin()
        val refusal = runCatching { node.modelStorage.remove(selected.id, null) }.exceptionOrNull()
        check(refusal is IllegalStateException && "hands-free" in refusal.message.orEmpty()) { "pinned removal is refused with a reason: $refusal" }
        check(node.modelStorage.registry.file(selected.id).isFile && node.speechEngineCloses == 0) { "a refused removal keeps the file and the engine" }
        pin.close()
        node.modelStorage.remove(other.id, null)
        check(node.speechEngineCloses == 0) { "removing a model that is not selected leaves the engine alone" }
        val file = node.modelStorage.registry.file(selected.id)
        node.modelStorage.remove(selected.id, null)
        check(node.speechEngineCloses == 1 && !file.exists()) { "the engine is released before the selected model is deleted" }
    }

    // Unload ends the load warning with the load it belonged to.
    node("notice").use { node ->
        node.modelStorage.loadNotice = "The smallest context may not fit."
        node.modelStorage.unload()
        check(node.modelStorage.loadNotice == null) { "unload clears the load notice" }
    }
    println("Library planning checks passed: one RAM source, Automatic rows at the planner's window, constant registry reads, speech reserve and removal, notice reset")
}
