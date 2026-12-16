package nodellm.android

import java.io.File
import nodellm.core.*

/** Regression: Work signatures are read newest first; chat, damaged and other-model files never join the Work warm-up. */
fun main() {
    val code = ModelTool("code.run", "Run code.", "code", "Code.")
    val tag = "tagA"
    val directory = java.nio.file.Files.createTempDirectory("work-signatures").toFile()
    fun write(folder: File, name: String, text: String, time: Long) = File(folder, name).apply { writeText(text); setLastModified(time) }
    try {
        val old = PrefixSignature.of(GenerationParameters(cacheOwner = "master", tools = listOf(code), skillContext = "old"), 3000, PrefixRate(1024, 40_000))
        val newer = old.copy(skillContext = "new")
        val chat = PrefixSignature.of(GenerationParameters(cacheOwner = "master", tools = listOf(ModelTool("skills.read", "Read.", "name", "Name."), ModelTool("user.ask", "Ask.", "question", "Question."), ModelTool("math.calc", "Calculate.", "expression", "Expression."))), 1200, PrefixRate(1024, 9_000))
        val workKind = PrefixSignature.kindOf(old.tools)
        write(directory, "$tag.$workKind.signature", old.encode(), 1_000L)
        write(directory, "$tag.${PrefixSignature.CHAT}.signature", chat.encode(), 2_000L)
        write(directory, "$tag.tools-000000000000.signature", "damaged", 3_000L)
        write(directory, "other.$workKind.signature", newer.encode(), 4_000L)
        write(directory, "$tag.tools-111111111111.signature", newer.encode(), 5_000L)
        val saved = PrefixSignatureFiles.workSignatures(directory, tag)
        check(saved.size == 2 && saved.all { PrefixSignature.kindOf(it.tools) != PrefixSignature.CHAT }) { "chat and damaged files are skipped: $saved" }
        check(saved.first() == newer && saved.last() == old) { "newest first: ${saved.map { it.skillContext }}" }
        check(PrefixWarmupChoice.chooseWork(saved, PrefixSignature.of(GenerationParameters(cacheOwner = "master"), 0)) == newer) { "the newest Work signature is the warm-up candidate" }
        check(PrefixSignatureFiles.workSignatures(File(directory, "missing"), tag).isEmpty()) { "no folder, no Work signatures" }
    } finally { directory.deleteRecursively() }
    println("Work signature file checks passed: newest first, chat, damaged and other-model files excluded")
}
