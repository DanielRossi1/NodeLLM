package nodellm.android

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import nodellm.core.*

/**
 * Speech (STT) and voice (TTS) paths of the model storage and library: a whisper .bin is registered but never loadable as a chat model
 * (the refusal text is what the API answers with 400), the speech verdict is an ESTIMATE, and an installed TTS package is listed only
 * under `tts`, never as a chat model.
 */
fun main(args: Array<String>) {
    val root = File(args.single()).also { check(it.mkdir()) }
    fun ggml(vocabulary: Int): ByteArray {
        val buffer = ByteBuffer.allocate(48).order(ByteOrder.LITTLE_ENDIAN)
        buffer.putInt(SpeechModelHeader.MAGIC)
        listOf(vocabulary, 1500, 384, 6, 4, 448, 384, 6, 4, 80, 1).forEach { buffer.putInt(it) }
        return buffer.array()
    }
    fun node(name: String) = NodeRuntime(File(root, name).also { check(it.mkdir()) }).also {
        it.context.manager.available = 4096L shl 20; it.context.manager.total = 16_000_000_000L; it.backend.acceptLoads = true
    }
    fun refused(block: () -> Unit): String = try { block(); error("expected a refusal") } catch (error: IllegalArgumentException) { error.message.orEmpty() }

    node("speech").use { node ->
        val directory = node.modelStorage.registry.directory.also { check(it.mkdirs()) }
        val file = File(directory, "model-00000000-0000-4000-8000-00000000b001.bin").apply { writeBytes(ggml(51865) + ByteArray(4096)) }
        val record = node.modelStorage.registry.register(file, "ggml-tiny")
        check(record.descriptor.isSpeechModel && record.descriptor.notLoadable != null) { "a whisper .bin is a speech model and not loadable" }
        val repository = AndroidModelRepository(node)
        val message = refused { repository.load(record.id) }
        check("speech-to-text model" in message && "Select it as the speech model" in message) { "the load refusal names the speech model: $message" }
        check(node.backend.nativeLoads == 0 && node.backend.mutationAttempts == 0) { "a refused speech load never reaches the native engine" }
        val library = repository.library()
        check((library["notLoadable"] as Map<*, *>)[record.id] == message) { "the library lists the same refusal text" }
        val memory = (library["memory"] as Map<*, *>)[record.id] as Map<*, *>
        check(memory["basis"] == "ESTIMATE" && memory["multilingual"] == true) { "the speech verdict is an estimate: $memory" }
        check(library["active"] == null) { "no chat model is active" }
        check(refused { repository.selectSpeech("00000000-0000-4000-8000-ffffffffffff") }.isNotEmpty()) { "an unknown id cannot be the speech model" }
        repository.selectSpeech(record.id)
        check(node.modelStorage.activeSpeech().current()?.path?.endsWith(file.name) == true) { "the selected speech model is the registered file" }
        check((repository.library()["speech"] as Map<*, *>).isNotEmpty()) { "the library carries the speech status" }
        check(node.modelStorage.speechPlanningReserve() == null || node.modelStorage.speechPlanningReserve()!! >= 0) { "the speech reserve is never negative" }
        println("Speech storage checks passed: .bin registered, load refused with the speech text, ESTIMATE verdict, selection")
    }

    node("tts").use { node ->
        val manifest = TtsCatalog.packages.first()
        val store = node.voiceModels.store
        val installId = store.begin()
        manifest.files.forEach { item -> java.io.RandomAccessFile(File(store.partialFolder(installId), item.name), "rw").use { it.setLength(item.bytes) } }
        val installed = store.commit(installId, manifest)
        val repository = AndroidModelRepository(node)
        val library = repository.library()
        check((library["models"] as List<*>).isEmpty()) { "a TTS package is never listed as a chat model" }
        check((library["memory"] as Map<*, *>).isEmpty() && (library["notLoadable"] as Map<*, *>).isEmpty()) { "a TTS package adds no model verdict" }
        val packages = (library["tts"] as Map<*, *>)["packages"] as List<*>
        val row = packages.map { it as Map<*, *> }.single { it["id"] == manifest.id }
        check(row["installed"] != null && row["active"] == false) { "the installed package is listed under tts, not selected yet" }
        check((row["license"] as Map<*, *>)["notice"] == manifest.license.notice && row["syntheticNotice"] == manifest.syntheticNotice) { "license and synthetic-audio notice are shown" }
        check(repository.ttsLibrary() == library["tts"]) { "ttsLibrary equals the tts part of the library" }
        repository.selectTts(installed.id, null, null)
        val active = (repository.ttsLibrary()["active"] as Map<*, *>)
        check(active["id"] == installed.id && active["voice"] == manifest.defaultVoiceId) { "a fresh selection takes the package default voice: $active" }
        repository.selectTts(installed.id, manifest.voices.last().id, null)
        check((repository.ttsLibrary()["active"] as Map<*, *>)["voice"] == manifest.voices.last().id) { "an explicit voice replaces the default" }
        repository.selectTts(installed.id, null, null)
        check((repository.ttsLibrary()["active"] as Map<*, *>)["voice"] == manifest.voices.last().id) { "re-selecting without a voice keeps the saved one" }
        check(refused { repository.selectTts(installed.id, -1, null) } == "Unknown voice") { "an unknown voice is refused" }
        check(refused { repository.selectTts("not-installed", null, null) } == "Voice model is not installed") { "a package that is not installed cannot be selected" }
        check(refused { repository.load(installed.id) }.isNotEmpty()) { "a TTS package id is not a chat model" }
        repository.removeTts(installed.id)
        check(store.list().isEmpty() && repository.ttsLibrary()["active"] == null) { "removal clears the package and the selection" }
        println("TTS storage checks passed: package listed only under tts, selection, refusals, removal")
    }
}
