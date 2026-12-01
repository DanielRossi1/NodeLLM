package nodellm.core

import com.google.gson.Gson
import java.io.File
import java.nio.file.Files
import java.util.UUID

/** A library saved before the metadata reader supported the architecture is read again from the weights, once. */
fun main() {
    val root = Files.createTempDirectory("registry-refresh-checks").toFile()
    try {
        val name = "model-${UUID.randomUUID()}.gguf"
        val weights = ScalarGgufFixture.write(File(root, name), ScalarGgufFixture.olmoeHeader)
        val stale = LocalModel(UUID.randomUUID().toString(), name, "OLMoE", weights.length(), "0".repeat(64),
            ModelDescriptor("olmoe", "OLMoE 1B 7B 0924 Instruct", "Q4_0", listOf("text"), 4096, weights.length(), layers = 16), 0)
        val library = File(root, "library.json")
        library.writeText(Gson().toJson(listOf(stale)))
        val registry = ModelRegistry(root)
        val refreshed = registry.list().single()
        check(refreshed.id == stale.id && refreshed.descriptor.kvBytes(2048) == 256L shl 20) { "$refreshed" }
        check(refreshed.descriptorVersion == ModelRegistry.DESCRIPTOR_VERSION) { "version ${refreshed.descriptorVersion}" }
        check(library.readText().contains("\"descriptorVersion\":${ModelRegistry.DESCRIPTOR_VERSION}")) { "saved library lacks the version" }
        // Listing again changes nothing on disk: the refresh runs once per stale record.
        val saved = library.readBytes()
        registry.list()
        check(library.readBytes().contentEquals(saved)) { "current library must not be rewritten" }
        // Weights that cannot be read keep their record unchanged instead of failing the whole library.
        val broken = File(root, "model-${UUID.randomUUID()}.gguf").apply { writeText("not a gguf") }
        val brokenRecord = stale.copy(id = UUID.randomUUID().toString(), fileName = broken.name, descriptorVersion = 0)
        library.writeText(Gson().toJson(listOf(brokenRecord)))
        val kept = registry.list().single()
        check(kept.descriptor == brokenRecord.descriptor && kept.descriptorVersion == 0) { "$kept" }
        // Regression: unreadable weights were inspected again on every listing; now only a change to the file reads them again.
        var reads = 0
        val counting = ModelRegistry(root, inspect = { reads++; ModelDescriptor.inspect(it) })
        library.writeText(Gson().toJson(listOf(brokenRecord)))
        counting.list(); counting.list()
        check(reads == 1) { "unreadable weights re-read on every listing: $reads" }
        broken.writeText("still not a gguf, changed")
        broken.setLastModified(broken.lastModified() + 2_000)
        counting.list()
        check(reads == 2) { "changed unreadable weights are read again: $reads" }
        // Regression (phone, 23 Nov): a version-2 record saved before streamLayout existed must be re-read, not kept as unknown.
        val layoutName = "model-${UUID.randomUUID()}.gguf"
        val layoutFile = GgufTestFile.write(File(root, layoutName), ScalarGgufFixture.olmoeHeader, olmoeTensors())
        val beforeLayout = LocalModel(UUID.randomUUID().toString(), layoutName, "OLMoE", layoutFile.length(), "0".repeat(64),
            ModelDescriptor("olmoe", "OLMoE 1B 7B 0924 Instruct", "Q4_0", listOf("text"), 4096, layoutFile.length(), layers = 16,
                keyDimensions = 128, valueDimensions = 128, kvHeads = 16), 0, descriptorVersion = 2)
        library.writeText(Gson().toJson(listOf(beforeLayout)))
        val relayout = registry.list().single { it.fileName == layoutName }
        check(relayout.descriptor.streamLayout != null && relayout.descriptorVersion == ModelRegistry.DESCRIPTOR_VERSION) { "$relayout" }
        println("Model registry refresh checks passed: stale descriptors re-read once and saved, unreadable weights keep their record, " +
            "a version-2 record without streamLayout is re-read")
    } finally { root.deleteRecursively() }
}
