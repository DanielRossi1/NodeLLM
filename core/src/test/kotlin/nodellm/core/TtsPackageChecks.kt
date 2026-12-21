package nodellm.core

import java.io.File
import java.nio.file.Files

private fun refused(action: () -> Unit) = runCatching(action).exceptionOrNull() is IllegalArgumentException

/** The voice catalog, manifest validation and the package store: complete packages only, atomic publish, recovery. */
fun main() {
    // The bundled catalog is valid and carries the verified numbers.
    val catalog = TtsCatalog.SUPERTONIC_3_INT8
    check(TtsCatalog.packages.map { it.id } == listOf("supertonic-3-int8") && TtsCatalog.find("supertonic-3-int8") === catalog && TtsCatalog.find("nope") == null)
    check(catalog.files.size == 7 && catalog.bytes == 3_700_147L + 36_416_150 + 78_400_833 + 25_991_073 + 517_168 + 262_144 + 8_253) { "sizes: ${catalog.bytes}" }
    check(catalog.revision == "cca5a0e6c96e1d2c720986bf7e75fcc81dee3ae4" && catalog.originRevision == "3cadd1ee6394adea1bd021217a0e650ede09a323")
    check(catalog.languages.first() == "it" && catalog.defaultLanguage == "it" && catalog.languages.size == 31 && catalog.voices.map { it.name } == listOf("F1", "F2", "F3", "F4", "F5", "M1", "M2", "M3", "M4", "M5"))
    check(catalog.license.id == "openrail-m" && "(e)" in catalog.license.notice && "machine generated" in catalog.license.notice && "machine generated" in catalog.syntheticNotice)
    check(catalog.files.map { it.role }.toSet() == setOf("duration_predictor", "text_encoder", "vector_estimator", "vocoder", "voice_style", "unicode_indexer", "config"))
    check(listOf(catalog.name, catalog.license.notice, catalog.syntheticNotice).none { Regex("google|openai|anthropic|claude", RegexOption.IGNORE_CASE).containsMatchIn(it) })

    // JSON round trip, and validation failures never produce a manifest.
    check(TtsPackageManifest.parse(TtsPackageManifest.toJson(catalog)) == catalog)
    check(refused { catalog.copy(id = "Bad Id").validate() } && refused { catalog.copy(revision = "main").validate() } && refused { catalog.copy(family = "other").validate() })
    check(refused { catalog.copy(files = emptyList()).validate() } && refused { catalog.copy(files = catalog.files + catalog.files[0]).validate() })
    check(refused { catalog.copy(files = listOf(catalog.files[0].copy(sha256 = "abc"))).validate() } && refused { catalog.copy(files = listOf(catalog.files[0].copy(bytes = 0))).validate() })
    check(refused { catalog.copy(files = listOf(catalog.files[0].copy(path = "../escape.onnx"))).validate() } && refused { catalog.copy(files = listOf(catalog.files[0].copy(path = "a\\b.onnx"))).validate() })
    check(refused { catalog.copy(defaultLanguage = "xx").validate() } && refused { catalog.copy(sampleRate = 5).validate() } && refused { catalog.copy(voices = emptyList()).validate() })
    check(refused { catalog.copy(license = catalog.license.copy(notice = " ")).validate() } && refused { catalog.copy(syntheticNotice = "").validate() })

    val root = Files.createTempDirectory("tts-store").toFile()
    try {
        val store = TtsPackageStore(nodellm.android.JavaPackageFiles, root.absolutePath)
        fun fill(id: String, skip: String? = null, short: String? = null) {
            val folder = File(store.partialFolder(id)).apply { mkdirs() }
            catalog.files.forEach { file ->
                if (file.name == skip) return@forEach
                java.io.RandomAccessFile(File(folder, file.name), "rw").use { it.setLength(if (file.name == short) file.bytes - 1 else file.bytes) }
            }
        }
        check(store.list().isEmpty() && store.installed(catalog.id) == null && store.bytes() == 0L)

        // A partial folder is never listed; an incomplete or wrongly sized one cannot be committed.
        val first = store.begin()
        fill(first, skip = "vocoder.int8.onnx")
        check(store.list().isEmpty() && store.get(first) == null)
        check(runCatching { store.commit(first, catalog) }.exceptionOrNull() is IllegalStateException) { "a missing file blocks the commit" }
        fill(first, short = "voice.bin")
        check(runCatching { store.commit(first, catalog) }.exceptionOrNull() is IllegalStateException) { "a wrong size blocks the commit" }
        check(store.list().isEmpty())

        // Commit publishes atomically: complete, listed, files resolved by role.
        fill(first)
        val installed = store.commit(first, catalog, now = 1234)
        check(installed.id == first && installed.createdAt == 1234L && store.list().single().id == first && store.installed(catalog.id)?.id == first)
        check(!File(store.partialFolder(first)).exists() && File(root, "tts/$first/package.json").isFile)
        check(File(installed.file("vocoder")!!).name == "vocoder.int8.onnx" && installed.file("nope") == null && store.bytes() == catalog.bytes)
        check(store.get("../../etc") == null && store.get("not-an-id") == null)

        // A listed package must still match the catalog and its sizes: a truncated or tampered record disappears from the list.
        File(root, "tts/$first/voice.bin").let { java.io.RandomAccessFile(it, "rw").use { f -> f.setLength(10) } }
        check(store.list().isEmpty()) { "a damaged package is not offered" }
        File(root, "tts/$first/voice.bin").let { java.io.RandomAccessFile(it, "rw").use { f -> f.setLength(517_168) } }
        check(store.list().size == 1)
        File(root, "tts/$first/package.json").writeText("""{"createdAt":1,"manifest":{"id":"supertonic-3-int8"}}""")
        check(store.list().isEmpty()) { "an invalid record is not offered" }
        store.remove(first); check(!File(root, "tts/$first").exists())

        // Recovery: interrupted removals finish, stray partial folders go, the one a journal owns stays.
        val keep = store.begin(); val stray = store.begin()
        val pending = File(root, "tts/${UUIDs.next()}.deleting").apply { mkdirs(); File(this, "x").writeText("x") }
        store.recover(keep)
        check(File(store.partialFolder(keep)).exists() && !File(store.partialFolder(stray)).exists() && !pending.exists())
        store.recover(); check(!File(store.partialFolder(keep)).exists())

        // Removal needs an installed package and a valid id.
        check(refused { store.remove("nope") } && refused { store.remove(UUIDs.next()) })
    } finally { root.deleteRecursively() }
    println("TtsPackageChecks passed")
}

private object UUIDs { fun next(): String = java.util.UUID.randomUUID().toString() }
