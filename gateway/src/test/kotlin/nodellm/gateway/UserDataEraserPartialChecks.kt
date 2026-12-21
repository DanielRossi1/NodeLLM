package nodellm.gateway

import com.google.gson.JsonParser
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest

/** Regression: erase stopped at the first failing step, leaving later data. Every step runs; failures are reported; a retry completes. */
fun main() {
    fun temp(name: String) = Files.createTempDirectory("eraser-$name").toFile()
    val workspaceRoot = temp("ws"); val knowledgeRoot = temp("kb"); val promptsRoot = temp("pr")
    try {
        val workspace = UserWorkspace(workspaceRoot); val prompts = PromptStore(promptsRoot)
        val knowledge = KnowledgeBase(knowledgeRoot, null)
        val eraser = UserDataEraser(workspace, null, knowledge, prompts, ActivityStore(temp("act"), now = { 1_000L }), null, null)
        workspace.saveChat("carol", null, JsonParser.parseString("""{"title":"Chat","messages":[]}""").asJsonObject)
        prompts.save("carol", null, "Title", "Text", null)
        val folder = File(knowledgeRoot, MessageDigest.getInstance("SHA-256").digest("carol".toByteArray()).joinToString("") { "%02x".format(it) }).apply { mkdirs() }
        File(folder, "x.txt").writeText("data")
        Files.setPosixFilePermissions(folder.toPath(), PosixFilePermissions.fromString("r-x------"))   // the delete of its content fails
        val failure = runCatching { eraser.erase("carol") }.exceptionOrNull()
        check(failure is IllegalStateException && "knowledge" in failure.message!! && "Retry" in failure.message!!) { "failure names the step: $failure" }
        check(workspace.list("carol").isEmpty() && prompts.list("carol").isEmpty()) { "steps before and after the failing one still ran" }
        Files.setPosixFilePermissions(folder.toPath(), PosixFilePermissions.fromString("rwx------"))
        eraser.erase("carol"); check(!folder.exists()) { "the retry finishes the erase" }
        eraser.erase("carol")   // idempotent
        println("User data eraser checks passed: all steps run, failures reported, retry completes")
    } finally { listOf(workspaceRoot, knowledgeRoot, promptsRoot).forEach { it.walkTopDown().forEach { f -> f.setWritable(true) }; it.deleteRecursively() } }
}
