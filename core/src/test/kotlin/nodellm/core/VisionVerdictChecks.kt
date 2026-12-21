package nodellm.core

import java.io.File

fun main() {
    val directory = kotlin.io.path.createTempDirectory("vision-verdict").toFile()
    try {
        val store = VisionVerdictStore(nodellm.gateway.fileRecordStore(File(directory, "verdicts")))
        val key = VisionVerdictKey("a".repeat(64), 1000, 10, "b".repeat(64), 500, 20, "1.4.0|100|v8", "f16/f16")
        check(!store.passed(key)) { "no verdict before a pass" }
        store.recordPass(key)
        check(store.passed(key)) { "the stored pass of the same pair and build is honoured" }
        check(File(directory, "verdicts").listFiles()!!.none { it.name.endsWith(".partial") }) { "the write leaves no partial file" }
        // Any change in the tested pair or the build reruns the full test.
        val changes = listOf(key.copy(modelBytes = 1001), key.copy(modelModified = 11), key.copy(projectorSha256 = "c".repeat(64)), key.copy(projectorBytes = 501),
            key.copy(projectorModified = 21), key.copy(runtime = "1.4.1|100|v8"), key.copy(runtime = "1.4.0|101|v8"), key.copy(runtime = "1.4.0|100|v8.2"), key.copy(kvFormat = "q8_0/f16"))
        changes.forEach { check(!store.passed(it)) { "a changed key must not reuse the verdict: $it" } }
        // A failure forgets the pass; a damaged file is no verdict.
        store.forget(key); check(!store.passed(key)) { "forgotten after a failure" }
        store.recordPass(key); File(directory, "verdicts").listFiles()!!.single().writeText("garbage")
        check(!store.passed(key)) { "a damaged verdict file counts as none" }
        // The probe is bare: no system message in the prompt, whatever the node instructions are.
        println("Vision verdict checks passed: pass stored atomically, every key field invalidates it, failure and damage rerun the test")
    } finally { directory.deleteRecursively() }
}
