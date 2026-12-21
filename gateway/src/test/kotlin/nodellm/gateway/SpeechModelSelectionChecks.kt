package nodellm.gateway

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import nodellm.core.ModelRegistry
import nodellm.core.SpeechModelHeader
import nodellm.core.SpeechModelSelection

/** The master's single active speech model: selection store, the ActiveSpeechModel provider over the library, and failure cases. */
fun main() {
    val root = File("build/speech-selection-checks").apply { deleteRecursively(); mkdirs() }
    val registry = ModelRegistry(root)
    val selection = SpeechModelSelection(fileRecordStore(root))
    check(selection.activeId() == null) { "nothing is selected at first" }
    val file = File(root, "model-${UUID.randomUUID()}.bin").apply { writeBytes(ggml(vocabulary = 51864) + ByteArray(4096)) }
    val record = registry.register(file, "Whisper tiny English")
    check(record.descriptor.isSpeechModel && record.fileName.endsWith(".bin")) { "a registered .bin is a speech model" }
    val provider: ActiveSpeechModel = LibraryActiveSpeechModel({ registry }, { selection })
    check(provider.current() == null) { "an unselected speech model is not active" }

    selection.select(record.id)
    check(selection.activeId() == record.id) { "selection is stored" }
    val active = provider.current()
    check(active != null && active.id == record.id && active.path == File(root, record.fileName).absolutePath && !active.multilingual) {
        "the provider returns the installed English-only file: $active"
    }
    check(selection.activeId() == record.id) { "reads do not change the stored selection" }

    val failure = runCatching { selection.select("not-a-uuid") }
    check(failure.isFailure) { "a selection must name a UUID" }
    check(selection.activeId() == record.id) { "a refused selection keeps the previous one" }

    file.delete()
    check(provider.current() == null) { "a selected model whose file is missing is not active" }
    registry.list()
    selection.select(null)
    check(selection.activeId() == null) { "a null selection clears the stored id" }

    val ghost = UUID.randomUUID().toString()
    selection.select(ghost)
    check(selection.activeId() == ghost && provider.current() == null) { "an unknown id is stored but not active" }
    File(root, SpeechModelSelection.NAME).writeText("{not json")
    check(selection.activeId() == null) { "an unreadable selection file reads as no selection" }
    println("Speech model selection checks passed: store, provider over the library, missing file, unknown id, refused id")
}

private fun ggml(vocabulary: Int): ByteArray {
    val buffer = ByteBuffer.allocate(48).order(ByteOrder.LITTLE_ENDIAN)
    buffer.putInt(SpeechModelHeader.MAGIC)
    listOf(vocabulary, 1500, 384, 6, 4, 448, 384, 6, 4, 80, 1).forEach { buffer.putInt(it) }
    return buffer.array()
}
