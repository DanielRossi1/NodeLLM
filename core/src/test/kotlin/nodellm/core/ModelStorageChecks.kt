package nodellm.core

import com.google.gson.Gson
import java.io.File
import java.nio.file.Files
import java.util.UUID

fun main() {
    val root=Files.createTempDirectory("model-storage-checks").toFile()
    val registry=ModelRegistry(root);val file=File(root,"library.json")
    try {
        check(registry.list().isEmpty())
        val weights=File(root,"model-${UUID.randomUUID()}.gguf").apply { writeText("untouched-weights") }
        val model=LocalModel(UUID.randomUUID().toString(),weights.name,"Test",weights.length(),"0".repeat(64),
            ModelDescriptor("llama","Test","Q4_K_M",listOf("text"),2048,weights.length()),0)
        val gson=Gson();val valid=gson.toJson(listOf(model));file.writeText(valid)
        check(registry.list().single()==model)
        for(invalid in listOf("{", "null", "{}", "[null]", gson.toJson(listOf(model,model)),
                valid.replace("\"descriptor\":{", "\"descriptor\":null,\"discarded\":{")," ".repeat(262145))) {
            file.writeText(invalid);val original=file.readBytes()
            for(action in listOf<()->Any>({ registry.list() },{ registry.remove(model.id) })) {
                val error=runCatching(action).exceptionOrNull();check(error is ModelDataUnavailable && error.resource==ModelDataResource.LIBRARY)
                check(file.readBytes().contentEquals(original) && weights.readText()=="untouched-weights")
                check(!File(root,"library.partial").exists())
            }
        }
        file.writeBytes(byteArrayOf(0x5b,0xff.toByte(),0x5d));check(runCatching { registry.list() }.exceptionOrNull() is ModelDataUnavailable)
        file.delete();file.mkdir();check(runCatching { registry.list() }.exceptionOrNull() is ModelDataUnavailable);file.delete()
        file.writeText(valid);check(registry.list().single()==model) { "Explicit backup restoration recovers the same registry" }
        val presets=ModelPresets(File(root,"presets"));val preset=ModelPreset()
        check(presets.get(model.id,preset)==preset);presets.save(model.id,preset)
        val saved=File(root,"presets/${model.id}.json");val validPreset=saved.readBytes()
        for(invalid in listOf("null","{","{\"contextSize\":-1}","{\"generation\":null}"," ".repeat(65537))) {
            saved.writeText(invalid)
            check(runCatching { presets.get(model.id,preset) }.exceptionOrNull().let { it is ModelDataUnavailable && it.resource==ModelDataResource.PRESET })
            check(saved.readText()==invalid)
        }
        saved.writeBytes(validPreset);check(presets.get(model.id,preset)==preset)
        val pending=File(root,"${weights.name}.deleting")
        check(weights.renameTo(pending));check(registry.list().single()==model && weights.exists() && !pending.exists())
        val refusing=ModelRegistry(root, { false })
        check(runCatching { refusing.remove(model.id) }.isFailure)
        check(refusing.list().single()==model && weights.readText()=="untouched-weights" && !pending.exists())
        registry.remove(model.id)
        check(registry.list().isEmpty() && !weights.exists() && !pending.exists())
        pending.writeText("interrupted after manifest commit")
        check(ModelRegistry(root).list().isEmpty() && !pending.exists())
        println("Model storage checks passed: typed corruption/size/UTF-8 diagnostics, preserved weights and metadata, explicit restoration, legacy defaults")
        println("Model deletion passed: real weight removal, retry after failure and crash recovery before/after manifest commit")
    } finally { root.deleteRecursively() }
}
