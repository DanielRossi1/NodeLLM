package nodellm.android

import java.io.File
import nodellm.core.*

/** Signatures are kept per kind of tool set: a Work run must not replace the plain chat signature, and old files are bounded. */
fun main() {
    val chat = listOf(ModelTool("skills.read", "Read a skill.", "name", "Skill."), ModelTool("user.ask", "Ask.", "question", "Question."), ModelTool("math.calc", "Calculate.", "expression", "Expression."))
    val work = chat + ModelTool("code.run", "Run code.", "code", "Code.")
    check(PrefixSignature.kindOf(chat) == PrefixSignature.CHAT) { "plain chat kind" }
    check(PrefixSignature.kindOf(emptyList()) != PrefixSignature.CHAT) { "no tools is not the plain chat kind: its prefix names no tools" }
    check(PrefixSignature.kindOf(work).startsWith("tools-")) { "a work tool makes another kind" }
    check(PrefixSignature.kindOf(work) == PrefixSignature.kindOf(work.reversed())) { "tool order does not change the kind" }
    check(PrefixSignature.kindOf(work) != PrefixSignature.kindOf(work + ModelTool("web.search", "Search.", "query", "Query."))) { "another work set is another kind" }
    val directory = java.nio.file.Files.createTempDirectory("prefix-kind").toFile()
    try {
        for (i in 0 until 5) File(directory, "tag.k$i.signature").apply { writeText("x"); setLastModified(1_000L * (i + 1)) }
        File(directory, "tag.signature").writeText("single-file form")
        File(directory, "other.k0.signature").writeText("other model")
        check(PrefixSignatureFiles.listed(directory, "tag").size == 5) { "listed excludes the old single-file form" }
        PrefixSignatureFiles.prune(directory, "tag")
        val kept = PrefixSignatureFiles.listed(directory, "tag").map { it.name }
        check(kept == listOf("tag.k4.signature", "tag.k3.signature", "tag.k2.signature")) { "three newest kept: $kept" }
        check(!File(directory, "tag.signature").exists()) { "old single-file form removed" }
        check(File(directory, "other.k0.signature").exists()) { "another model's signatures untouched" }
    } finally { directory.deleteRecursively() }
    println("Prefix kind checks passed: signatures are per tool-set kind, the chat kind is fixed, and three per model are kept")
}
