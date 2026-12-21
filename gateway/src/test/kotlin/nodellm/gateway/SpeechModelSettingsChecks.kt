package nodellm.gateway

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import nodellm.core.ModelDescriptor
import nodellm.core.SpeechModelHeader

/** A speech model (.bin) has no presets or KV settings: the settings paths refuse it with a clear text instead of reading it as GGUF. */
fun main() {
    val root = File("build/speech-settings-checks").apply { deleteRecursively(); mkdirs() }
    val buffer = ByteBuffer.allocate(48 + 4096).order(ByteOrder.LITTLE_ENDIAN)
    buffer.putInt(SpeechModelHeader.MAGIC)
    listOf(51864, 1500, 384, 6, 4, 448, 384, 6, 4, 80, 1).forEach { buffer.putInt(it) }
    val speech = File(root, "ggml-tiny.bin").apply { writeBytes(buffer.array()) }
    val refused = runCatching { ChatModelFile.checked(ModelDescriptor.describe(speech)) }.exceptionOrNull()
    check(refused is ModelNotConfigurable && refused.message == "This is a speech model; it has no presets/KV settings.") { "a speech model is refused with the clear text: $refused" }
    check(refused is IllegalArgumentException) { "it stays an argument error for callers that map those to 400" }
    // The admin route turns it into a 400 that carries the text, not the generic "check the highlighted fields".
    val reply = AdminRoutes.speechRefusal(refused as ModelNotConfigurable)
    check(reply.status == 400 && reply.body.contains("This is a speech model; it has no presets/KV settings.") && reply.body.contains("SPEECH_MODEL")) { reply.body }
    println("Speech model settings checks passed: refusal text, 400 reply")
}
