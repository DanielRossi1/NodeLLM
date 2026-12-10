package nodellm.gateway

import com.google.gson.JsonParser
import nodellm.core.*
import java.nio.file.Files

private fun tempDir(name: String) = Files.createTempDirectory("purge-resume-$name").toFile().also { it.deleteOnExit() }

/** A crash between the data erase and the key removal is completed by the next purge or client listing. */
fun main() {
    val master = Identity("master", "native-master", Role.MASTER, Scopes.user)
    var saved = emptyList<KeyRecord>(); var diskFails = false
    val keys = KeyRegistry(persist = { if (diskFails && it.none { r -> r.settings?.purgePending == true } ) error("crash"); saved = it })
    val workspace = UserWorkspace(tempDir("workspace"))
    val eraser = UserDataEraser(workspace, null, knowledge = null, prompts = PromptStore(tempDir("prompts")),
        activity = ActivityStore(tempDir("activity"), now = { 1_000L }), conversations = null, skills = null)
    val issued = keys.issue(master, Channel.NATIVE, "gone", Scopes.user)
    val owner = keys.details(master, Channel.NATIVE).single().first
    workspace.saveChat(owner.userId, null, JsonParser.parseString("""{"title":"Chat","messages":[]}""").asJsonObject)
    keys.revoke(master, Channel.NATIVE, issued.id)
    JobEngine(PriorityScheduler(QueuePolicy()), null).use { engine ->
        diskFails = true   // the forget write fails after the mark and the erase were written
        check(runCatching { UserPurge(keys, engine, null, eraser).purge(master, Channel.NATIVE, owner) }.isFailure)
        check(workspace.list(owner.userId).isEmpty()) { "the data was erased before the crash" }
        check(saved.single().settings!!.purgePending) { "the durable mark survives the crash" }

        diskFails = false  // restart: a new registry reads the stored records
        val restarted = KeyRegistry(saved, persist = { saved = it })
        check(restarted.details(master, Channel.NATIVE).single().second.purgePending)
        check(UserPurge(restarted, engine, null, eraser).resume(master, Channel.NATIVE) == 1)
        check(restarted.details(master, Channel.NATIVE).isEmpty() && saved.isEmpty()) { "the interrupted purge was completed" }
    }
    println("User purge resume checks passed: mark before erase, interrupted purge completed on restart")
}
