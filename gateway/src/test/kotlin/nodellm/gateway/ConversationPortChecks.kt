package nodellm.gateway

import java.io.File
import java.util.UUID

/** The conversation domain runs unchanged on the in-memory port and on the file adapter: create, append, read, list, delete. */
private fun lifecycle(label: String, store: ConversationStore) {
    val owner = UUID.randomUUID().toString()
    val other = UUID.randomUUID().toString()
    val id = UUID.randomUUID().toString()
    fun row(output: String) = mapOf("id" to id, "state" to "COMPLETED", "createdAt" to 1L, "output" to output)
    store.admit(owner, id, row("first"), emptySet())
    check(store.read(owner, id)?.get("output")?.asString == "first") { "$label: created chat is readable" }
    store.save(owner, id, row("second"))
    check(store.read(owner, id)?.get("output")?.asString == "second") { "$label: appended snapshot replaces the chat" }
    check(store.list(owner).map { it.get("id").asString } == listOf(id)) { "$label: owner lists the chat" }
    check(store.list(other).isEmpty() && store.read(other, id) == null) { "$label: another owner cannot see the chat" }
    check(store.retainedRecords().any { it.get("id")?.asString == id }) { "$label: retained records include the chat" }
    store.purgeRuns(owner, setOf(id))
    check(store.read(owner, id) == null && store.list(owner).isEmpty()) { "$label: deleted chat is gone" }
}

fun main() {
    lifecycle("memory port", ConversationStore(MemoryRecordNamespaces()))
    val root = File("build/conversation-port/${UUID.randomUUID()}").apply { check(mkdirs()) }
    try {
        lifecycle("file adapter", ConversationStore(root))
    } finally { root.deleteRecursively() }
    println("Conversation port checks passed: the domain runs on the in-memory port and the file adapter")
}
