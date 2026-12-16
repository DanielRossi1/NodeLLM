package nodellm.gateway

import java.io.File
import java.util.UUID

/** The prompt library runs unchanged on the in-memory port and on the file adapter, where the directory does not exist yet. */
private fun promptLifecycle(label: String, store: PromptStore) {
    val owner = UUID.randomUUID().toString()
    val other = UUID.randomUUID().toString()
    val id = store.save(owner, null, "Riassunto", "Riassumi:", null)["id"].asString
    check(store.get(owner, id)?.get("title")?.asString == "Riassunto") { "$label: saved prompt is readable" }
    check(store.list(owner).size == 1 && store.list(other).isEmpty()) { "$label: owners are isolated" }
    store.save(owner, id, "Breve", "Riassumi in breve:", null)
    check(store.get(owner, id)?.get("version")?.asLong == 2L) { "$label: an edit grows the version" }
    check(store.delete(owner, id) && store.list(owner).isEmpty()) { "$label: deleted prompt is gone" }
    store.save(owner, null, "Altro", "Testo", null)
    store.purge(owner)
    check(store.list(owner).isEmpty()) { "$label: purge removes the library" }
}

/** Activity aggregates run unchanged on the in-memory port and on the file adapter, where the directory does not exist yet. */
private fun activityLifecycle(label: String, store: ActivityStore) {
    val user = UUID.randomUUID().toString()
    val other = UUID.randomUUID().toString()
    store.record(user, ActivitySample("model", "chat", 3, 2, 10, 4))
    store.record(user, ActivitySample("model", "chat", 1, 1, 5, null))
    val buckets = store.view(user)["buckets"] as List<*>
    check(buckets.size == 1 && (buckets[0] as ActivityBucket).let { it.requests == 2L && it.input == 4L && it.unknown == 0L }) {
        "$label: aggregates are summed per day"
    }
    check((store.view(other)["buckets"] as List<*>).isEmpty()) { "$label: owners are isolated" }
    store.purge(user)
    check((store.view(user)["buckets"] as List<*>).isEmpty()) { "$label: purge removes the aggregates" }
}

fun main() {
    val now = 1_000_000L * 86_400_000
    promptLifecycle("memory port", PromptStore(MemoryRecordNamespaces().open("prompts")))
    activityLifecycle("memory port", ActivityStore(MemoryRecordNamespaces().open("activity"), { now }))
    val root = File("build/store-port/${UUID.randomUUID()}").apply { check(mkdirs()) }
    try {
        promptLifecycle("file adapter", PromptStore(File(root, "prompts")))
        activityLifecycle("file adapter", ActivityStore(File(root, "activity"), { now }))
    } finally { root.deleteRecursively() }
    println("Store port checks passed: prompt library and activity storage agree on the in-memory port and the file adapter")
}
