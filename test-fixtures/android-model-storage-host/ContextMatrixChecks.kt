package nodellm.android

import com.google.gson.GsonBuilder
import com.google.gson.JsonParser
import java.io.File
import nodellm.core.*

fun main(args: Array<String>) {
    val root = File(args.single()).also { check(it.mkdir()) }
    data class Case(val name: String, val header: Long, val cached: Long, val requested: Int,
                    val allowed: Boolean, val corrupt: Boolean = false)
    val cases = listOf(Case("stale-high", 2048, 262144, 4096, false), Case("stale-low", 32768, 2048, 4096, true),
        Case("equal-valid", 8192, 8192, 8192, true), Case("equal-invalid", 2048, 2048, 4096, false),
        Case("corrupt", 2048, 262144, 4096, false, true))
    val results = mutableListOf<Map<String, Any?>>()
    for (case in cases) for (automatic in listOf(false, true)) for (viaRepository in listOf(false, true)) {
        val name = "${case.name}-$automatic-$viaRepository"
        val directory = File(root, name).also { check(it.mkdir()) }
        NodeRuntime(directory).use { node ->
            val files = node.modelStorage.registry.directory.also { check(it.mkdir()) }
            val file = File(files, "model-00000000-0000-4000-8000-000000000001.gguf")
            ContextGgufFixture.write(file, case.header)
            val record = node.modelStorage.registry.register(file, "Synthetic context")
            val manifest = File(files, "library.json")
            val rows = JsonParser.parseString(manifest.readText()).asJsonArray
            rows.single().asJsonObject.getAsJsonObject("descriptor").addProperty("contextLength", case.cached)
            manifest.writeText(rows.toString())
            if (case.corrupt) file.writeBytes(byteArrayOf(1, 2, 3))
            val original = mapOf(file to file.readBytes().toList(), manifest to manifest.readBytes().toList())
            val preset = ModelPreset(contextSize = case.requested, automatic = automatic)
            val error = runCatching {
                if (viaRepository) AndroidModelRepository(node).savePreset(record.id, preset)
                else node.modelStorage.savePreset(record.id, preset)
            }.exceptionOrNull()
            val persisted = node.modelPresets.contains(record.id)
            val unchanged = original.all { (path, bytes) -> path.readBytes().toList() == bytes }
            val correct = (error == null) == case.allowed && persisted == case.allowed && unchanged && node.backend.mutationAttempts == 0
            results += mapOf("case" to name, "allowed" to case.allowed, "accepted" to (error == null),
                "persisted" to persisted, "error" to error?.message, "sourceFilesUnchanged" to unchanged,
                "nativeMutationAttempts" to node.backend.mutationAttempts, "pass" to correct)
        }
    }
    val mismatches = results.count { it["pass"] != true }
    println(GsonBuilder().serializeNulls().create().toJson(mapOf("cases" to results.size, "mismatches" to mismatches,
        "results" to results, "actualAndroidSourcesOnJvm" to true, "androidPlatformExecuted" to false,
        "phoneActions" to 0, "nativeInferences" to 0)))
    check(mismatches == 0) { "$mismatches context-persistence cases differ" }
}
