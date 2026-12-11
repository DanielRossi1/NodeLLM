package nodellm.core

import java.io.File
import java.nio.file.Files

fun main() {
    val dir = Files.createTempDirectory("atomic-write").toFile()
    try {
        val target = File(dir, "state.json")
        AtomicWrite.write(target, "old".toByteArray(), "save failed")
        AtomicWrite.write(target, "new".toByteArray(), "save failed")
        check(target.readText() == "new" && dir.list()!!.toList() == listOf("state.json")) { "replace keeps one durable file" }
        val fault = runCatching { AtomicWrite.write(target, "lost".toByteArray(), "save failed") { if (it == "rename") error("injected") } }
        check(fault.isFailure && target.readText() == "new" && !File(dir, "state.json.partial").exists()) { "failure keeps old content and cleans the temporary file" }
        val blocked = File(dir, "blocked").apply { mkdirs(); File(this, "child").writeText("x") }
        val refused = runCatching { AtomicWrite.write(blocked, "x".toByteArray(), "Could not save") }.exceptionOrNull()
        check(refused is IllegalStateException && refused.message == "Could not save" && !File(dir, "blocked.partial").exists()) { "rename failure is an actionable IllegalStateException" }
        AtomicWrite.syncDirectory(File(dir, "missing"))
        println("AtomicWrite checks passed")
    } finally { dir.deleteRecursively() }
}
