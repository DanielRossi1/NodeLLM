package nodellm.core

import java.io.File
import java.io.ByteArrayOutputStream

fun main() {
    val root = File("build/metadata-tests").apply { deleteRecursively(); mkdirs() }
    val bytes = ByteArrayOutputStream()
    fun number(value: Long, count: Int) { repeat(count) { bytes.write((value shr (it * 8)).toInt() and 255) } }
    fun string(value: String) { val data = value.toByteArray(); number(data.size.toLong(),8); bytes.write(data) }
    fun field(key: String, type: Int, value: String) { string(key); number(type.toLong(),4); string(value) }
    number(0x46554747,4); number(3,4); number(0,8); number(9,8)
    field("general.architecture",8,"llama"); field("general.name",8,"Fixture without filename hints")
    string("general.file_type"); number(4,4); number(15,4)
    field("tokenizer.ggml.model",8,"llama")
    string("tokenizer.ggml.tokens"); number(9,4); number(8,4); number(2,8); string("a"); string("b")
    for ((key,value) in mapOf("llama.block_count" to 2,"llama.attention.head_count_kv" to 2,"llama.attention.key_length" to 4,"llama.attention.value_length" to 4)) {
        string(key); number(4,4); number(value.toLong(),4)
    }
    val file = File(root,"model-${java.util.UUID.randomUUID()}.gguf").apply { writeBytes(bytes.toByteArray()) }
    val descriptor = ModelDescriptor.inspect(file)
    check(descriptor.declaredInputs == listOf("text") && descriptor.quantization == "Q4_K_M")
    check(descriptor.name == "Fixture without filename hints" && descriptor.kvBytes(128) == 16384L)
    val registry = ModelRegistry(root); val record = registry.register(file,"fixture")
    check(ModelRegistry(root).get(record.id) == record && registry.file(record.id) == file)
    check(registry.register(file,"same").id == record.id)
    val truncated = File(root,"truncated.gguf").apply { writeBytes(bytes.toByteArray().dropLast(1).toByteArray()) }
    check(runCatching { ModelDescriptor.inspect(truncated) }.isFailure)
    check(runCatching { registry.register(truncated,"invalid") }.isFailure)
    registry.remove(record.id); check(!file.exists() && registry.list().isEmpty())
    val oversized = File(root,"model-${java.util.UUID.randomUUID()}.gguf").apply { writeBytes(bytes.toByteArray()) }
    check(runCatching { registry.register(oversized,"fixture",license="x".repeat(262144)) }.isFailure)
    check(registry.list().isEmpty())
    val skills = SkillLibrary(File(root,"skills"))
    val skill = skills.save(null,"Concise","Master","Rispondi in italiano.",true)
    check(SkillLibrary(File(root,"skills")).list().single() == skill)
    check(skills.context().contains(skill.content))
    skills.save(skill.id,skill.name,skill.source,skill.content,false); check(skills.context().isEmpty())
    check(runCatching { skills.save(null,"Huge","Master","x".repeat(1536),true) }.isFailure)
    skills.remove(skill.id); check(skills.list().isEmpty())
    repeat(16) { runCatching { skills.save(null,"Escaped $it","Master","\u0000".repeat(1536),false) } }
    check(SkillLibrary(File(root,"skills")).list().size < 16 && File(root,"skills/skills.json").length() <= 65536)
    check(ServerPorts.migrate(8443,false) == 8080 && ServerPorts.migrate(8443,true) == 8443)
    check(ServerPorts.migrate(9000,false) == 9000 && ServerPorts.migrate(0,false) == 8080)
    println("Metadata checks passed: bounded GGUF, metadata inputs/quantization/KV, registry persistence, skills provenance/budget, static port migration")
}
