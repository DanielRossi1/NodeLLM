package nodellm.gateway

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

/** Crash points of a run purge: every stop leaves only whole states, and the next read completes the purge. */
private class Crash(val file: String, val stage: String)

private fun journal(root: File, crash: AtomicReference<Crash?>) = ConversationStore(root, ConversationFiles { name, stage ->
    if (crash.get()?.let { it.file == name && it.stage == stage } == true) throw IOException("injected $name $stage")
})
private fun admit(store: ConversationStore, user: String, id: String, chat: String) =
    store.admit(user, id, mapOf("id" to id, "state" to "COMPLETED", "createdAt" to 1L, "chat" to chat), emptySet())
private fun listed(store: ConversationStore, user: String) = store.list(user).map { it.get("id").asString }.toSet()
private fun onDisk(root: File, id: String) = root.walkTopDown().any { it.name == "$id.json" }

fun main() {
    val user = "journal-owner"; val chat = UUID.randomUUID().toString()
    val ids = List(3) { UUID.randomUUID().toString() }
    val (first, second, kept) = ids
    fun fixture(): Pair<File, ConversationStore> = Files.createTempDirectory("chat-run-journal").toFile().let { root ->
        val store = ConversationStore(root); ids.forEach { admit(store, user, it, chat) }
        root to store
    }
    // 1. Failure before the intent is committed: nothing changes and the runs stay readable.
    run {
        val (root, _) = fixture(); val crash = AtomicReference(Crash("purge.intent", "rename"))
        val store = journal(root, crash)
        runCatching { store.purgeRuns(user, setOf(first, second)) }.onFailure { check(it is IOException) }
        check(listed(ConversationStore(root), user) == ids.toSet()) { "failed intent changed the journal" }
    }
    // 2. Crash between two file removals, then a restart: the purge completes whole and the kept run survives.
    run {
        val (root, _) = fixture(); val crash = AtomicReference(Crash("$second.json", "remove"))
        runCatching { journal(root, crash).purgeRuns(user, setOf(first, second)) }
        val restarted = ConversationStore(root)
        check(listed(restarted, user) == setOf(kept)) { "restart did not complete the purge" }
        check(!onDisk(root, first) && !onDisk(root, second) && onDisk(root, kept)) { "purged files remain" }
        check(root.walkTopDown().none { it.name == "purge.intent" })
    }
    // 3. Crash after the index no longer lists the runs but before the intent is cleared: the restart finishes cleanly.
    run {
        val (root, _) = fixture(); val crash = AtomicReference(Crash("purge.intent", "remove"))
        runCatching { journal(root, crash).purgeRuns(user, setOf(first, second)) }
        check(listed(ConversationStore(root), user) == setOf(kept)) { "intent left after restart" }
        check(root.walkTopDown().none { it.name == "purge.intent" })
    }
    println("ChatRunJournalChecks PASS")
}
