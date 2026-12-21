package nodellm.gateway

import java.io.IOException
import java.util.UUID
import nodellm.core.QueueFull

fun main() {
    // Real filesystem commit failure: candidate path occupied after the intent, before rename.
    RetentionFixture().use { f ->
        val id = UUID.randomUUID().toString()
        val files = ConversationFiles { name, step -> if (name == "$id.json" && step == "rename") check(f.directory.resolve(name).mkdir()) }
        check(runCatching { f.admit(ConversationStore(f.root, files), id) }.isFailure)
        check(f.ids() == f.ids.toSet()); f.originals()
        check(f.directory.resolve("$id.json").isDirectory) // Refused cleanup of an unexpected directory.
    }
    var faults = 0
    for (target in 1..3) for (step in listOf("write", "sync", "rename")) RetentionFixture().use { f ->
        var writes = 0
        val files = ConversationFiles { _, phase ->
            if (phase == "write") writes++
            if (writes == target && phase == step) throw IOException("Injected $target/$step")
        }
        val id = UUID.randomUUID().toString()
        check(runCatching { f.admit(ConversationStore(f.root, files), id) }.isFailure)
        check(f.ids() == f.ids.toSet()); f.originals()
        check(ConversationStore(f.root).read(f.owner, id) == null)
        val fresh = f.admit(ConversationStore(f.root))
        check(f.ids() == f.ids.drop(1).toSet() + fresh); f.originals(setOf(f.ids.first()))
        faults++
    }
    // Abrupt boundary after each rename; recovery chooses the manifest, never replays an action.
    for (target in 1..3) RetentionFixture().use { f ->
        var commits = 0
        val files = ConversationFiles { _, step -> if (step == "committed" && ++commits == target) throw RetentionCrash() }
        val id = UUID.randomUUID().toString()
        check(runCatching { f.admit(ConversationStore(f.root, files), id) }.exceptionOrNull() is RetentionCrash)
        val committed = target == 3
        check(f.ids() == if (committed) f.ids.drop(1).toSet() + id else f.ids.toSet())
        f.originals() // Oldest physical snapshot remains until post-commit housekeeping.
        // A newer saved record is never overwritten by recovery of another pending ID.
        val updated = f.row(f.ids.last(), 999)
        val restored = ConversationStore(f.root); restored.save(f.owner, f.ids.last(), updated)
        val fresh = f.admit(restored)
        check(fresh in f.ids(restored) && restored.read(f.owner, f.ids.last())!!.get("createdAt").asLong == 999L)
        check(!f.directory.resolve("$id.json").exists() || committed)
        check(f.directory.listFiles()!!.count { it.extension == "json" } == 100)
    }
    RetentionFixture().use { f ->
        val old = f.ids.first()
        val files = ConversationFiles { name, step -> if (name == "$old.json" && step == "remove") throw IOException("No delete") }
        val store = ConversationStore(f.root, files)
        val id = f.admit(store)
        check(f.ids(store) == f.ids.drop(1).toSet() + id && store.read(f.owner, old) == null)
        check(f.directory.listFiles()!!.count { it.extension == "json" } == 101)
        repeat(3) { check(runCatching { f.admit(store) }.isFailure) }
        check(f.directory.listFiles()!!.count { it.extension == "json" } == 101)
        store.save(f.owner, id, f.row(id, 999)); f.originals()
        val fresh = f.admit(ConversationStore(f.root))
        check(fresh in f.ids() && f.directory.listFiles()!!.count { it.extension == "json" } == 100)
        check(runCatching { store.save(f.owner, old, f.row(old)) }.isFailure) // No late resurrection.
    }
    RetentionFixture().use { f ->
        val store = ConversationStore(f.root)
        check(runCatching { f.admit(store, active = f.ids.toSet()) }.exceptionOrNull() is QueueFull)
        check(f.ids() == f.ids.toSet()); f.originals()
        val oversized = UUID.randomUUID().toString()
        check(runCatching { store.admit(f.owner, oversized, f.row(oversized) + ("output" to "x".repeat(524_288)), emptySet()) }.isFailure)
        val id = f.admit(store, active = setOf(f.ids.first()))
        check(f.ids() == (f.ids.toSet() - f.ids[1]) + id); f.originals(setOf(f.ids[1]))
        // Corrupt or missing indexed data fails closed, never falls back to an empty directory scan.
        val manifest = f.directory.resolve("retention.index"); val original = manifest.readBytes()
        manifest.writeText("{\"version\":7}")
        check(runCatching { store.list(f.owner) }.isFailure && runCatching { f.admit(store) }.isFailure)
        check(manifest.readText() == "{\"version\":7}")
        manifest.writeBytes(original)
        // A missing or damaged journal never blocks the others: it is skipped and quarantined, and a new run is still admitted at the limit.
        // Only the journal being read for a continuation fails closed.
        val damaged = f.ids[5]
        f.directory.resolve("$damaged.json").writeText("{not json")
        check(f.directory.resolve("$id.json").delete())
        val reopened = ConversationStore(f.root) // A fresh process: nothing cached from before the damage.
        check(runCatching { reopened.read(f.owner, damaged) }.isFailure) // Fail closed for the journal read for a continuation.
        check(runCatching { reopened.read(f.owner, id) }.isFailure)
        val listed = reopened.list(f.owner).map { it.get("id").asString }.toSet()
        check(damaged !in listed && id !in listed && listed.size == 98)
        check(f.directory.resolve("$damaged.json.damaged").readText() == "{not json" && !f.directory.resolve("$damaged.json").exists())
        check(reopened.read(f.owner, damaged) == null && reopened.read(f.owner, f.ids[6]) != null)
        check(ConversationStore(f.root).list(f.owner).size == 98)
        // At the limit with an unreadable journal inside: the admission succeeds instead of failing for good.
        val full = RetentionFixture()
        full.use { g ->
            g.directory.resolve("${g.ids[10]}.json").writeText("not json at all")
            g.directory.resolve("${g.ids[11]}.json").delete()
            val fresh = g.admit(ConversationStore(g.root))
            check(fresh in g.ids(ConversationStore(g.root)) && g.directory.resolve("${g.ids[10]}.json.damaged").exists())
            check(g.ids(ConversationStore(g.root)).size == 99)
        }
        check(store.list(UUID.randomUUID().toString()).isEmpty())
    }
    val memory = ConversationStore(); val owner = UUID.randomUUID().toString()
    val ids = (0..100).map { UUID.randomUUID().toString() }
    ids.forEachIndexed { index, id -> memory.admit(owner, id, mapOf("id" to id, "state" to "COMPLETED", "createdAt" to index), emptySet()) }
    check(memory.list(owner).size == 100 && memory.read(owner, ids.first()) == null)
    println("Conversation retention passed: real failed rename, $faults I/O faults, 3 crash boundaries, bounded deferred cleanup, legacy migration, active IDs, RAM, corruption, ownership, no restoration/replay")
}
