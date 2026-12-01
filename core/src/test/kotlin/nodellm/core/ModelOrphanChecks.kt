package nodellm.core

import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID

/** BUG-029: weights left by an interrupted import are listed and removable; registered, downloading and deleting files never are. */
fun main() {
    val root = File("build/model-orphan-tests").apply { deleteRecursively(); mkdirs() }
    val header = ByteArrayOutputStream()
    fun number(value: Long, count: Int) { repeat(count) { header.write((value shr (it * 8)).toInt() and 255) } }
    fun string(value: String) { val data = value.toByteArray(); number(data.size.toLong(), 8); header.write(data) }
    number(0x46554747, 4); number(3, 4); number(0, 8); number(3, 8)
    string("general.architecture"); number(8, 4); string("llama")
    string("tokenizer.ggml.model"); number(8, 4); string("llama")
    string("tokenizer.ggml.tokens"); number(9, 4); number(8, 4); number(2, 8); string("a"); string("b")
    fun weights(name: String) = File(root, name).apply { writeBytes(header.toByteArray()) }
    val registry = ModelRegistry(root)
    val kept = registry.register(weights("model-${UUID.randomUUID()}.gguf"), "registered")
    val interrupted = weights("model-${UUID.randomUUID()}.gguf.new")
    val unregistered = weights("model-${UUID.randomUUID()}.gguf")
    val downloading = weights("model-${UUID.randomUUID()}.gguf.partial")
    val deleting = weights("model-${UUID.randomUUID()}.gguf.deleting")
    val foreign = weights("notes.gguf")
    check(registry.unregistered().map { it.name } == listOf(interrupted.name, unregistered.name).sorted()) { registry.unregistered().toString() }
    // Only named, still-unregistered files go; a registered or unknown name is ignored, never deleted.
    val freed = registry.removeUnregistered(setOf(interrupted.name, kept.fileName, "model-${UUID.randomUUID()}.gguf"))
    check(freed == header.size().toLong() && !interrupted.exists() && File(root, kept.fileName).isFile)
    // A file registered after the listing is kept even when the cleanup still names it.
    val late = registry.register(unregistered, "registered meanwhile")
    check(registry.removeUnregistered(setOf(unregistered.name)) == 0L && registry.get(late.id).fileName == unregistered.name)
    check(downloading.isFile && foreign.isFile && registry.unregistered().isEmpty())
    check(!deleting.exists()) { "the deletion journal is the registry's own recovery, untouched by cleanup" }
    root.deleteRecursively()
    println("Model orphan checks passed: interrupted imports listed and removed, registered/partial/foreign files kept, late registration safe")
}
