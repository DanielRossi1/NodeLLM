package nodellm.android

import nodellm.gateway.ConversationFiles
import nodellm.gateway.ConversationStore
import java.io.File
import java.io.IOException
import java.util.UUID

internal object RetentionTargetChecks {
    fun check(root: File): Map<String, Any> {
        fun fixture() = RetentionTargetFixture(root.resolve(UUID.randomUUID().toString()))
        var io = 0
        for (target in 1..3) for (phase in listOf("write", "sync", "rename")) fixture().use { f ->
            var writes = 0
            val files = ConversationFiles { _, stage ->
                if (stage == "write") writes++
                if (writes == target && stage == phase) throw IOException("Fixture $target/$phase")
            }
            val id = UUID.randomUUID().toString()
            check(runCatching { f.admit(ConversationStore(f.root, files), id) }.isFailure)
            check(f.selected() == f.ids.toSet()); f.originals()
            check(ConversationStore(f.root).read(f.owner, id) == null)
            f.admit(); check(f.count() == 100); io++
        }
        var boundaries = 0
        for (target in 1..3) fixture().use { f ->
            var commits = 0
            val files = ConversationFiles { _, stage -> if (stage == "committed" && ++commits == target) throw RetentionTargetCrash() }
            val id = UUID.randomUUID().toString()
            check(runCatching { f.admit(ConversationStore(f.root, files), id) }.exceptionOrNull() is RetentionTargetCrash)
            check(f.selected() == if (target == 3) f.ids.drop(1).toSet() + id else f.ids.toSet()); f.originals()
            val store = ConversationStore(f.root); val stable = f.ids.last()
            store.save(f.owner, stable, f.row(stable, 999)); val bytes = f.directory.resolve("$stable.json").readBytes()
            f.admit(store); check(f.directory.resolve("$stable.json").readBytes().contentEquals(bytes) && f.count() == 100)
            boundaries++
        }
        var recovery = 0
        for (committed in listOf(false, true)) for (phase in listOf("remove", "write", "sync", "rename")) fixture().use { f ->
            var commits = 0
            val crash = ConversationFiles { _, stage -> if (stage == "committed" && ++commits == if (committed) 3 else 2) throw RetentionTargetCrash() }
            check(runCatching { f.admit(ConversationStore(f.root, crash)) }.exceptionOrNull() is RetentionTargetCrash)
            val expected = f.selected()
            val blocked = ConversationStore(f.root, ConversationFiles { name, stage ->
                if (stage == phase && (phase == "remove" || name == "retention.index")) throw IOException("Fixture recovery $phase")
            })
            check(runCatching { f.admit(blocked) }.isFailure && f.selected() == expected)
            f.admit(); check(f.count() == 100); recovery++
        }
        fixture().use { f ->
            val id = UUID.randomUUID().toString()
            val files = ConversationFiles { name, stage -> if (name == "$id.json" && stage == "rename") check(f.directory.resolve(name).mkdir()) }
            check(runCatching { f.admit(ConversationStore(f.root, files), id) }.isFailure)
            check(f.selected() == f.ids.toSet()); f.originals(); check(f.directory.resolve("$id.json").isDirectory)
        }
        fixture().use { f ->
            val old = f.ids.first()
            val store = ConversationStore(f.root, ConversationFiles { name, stage -> if (name == "$old.json" && stage == "remove") throw IOException("Fixture delete denied") })
            val id = f.admit(store); check(f.selected(store) == f.ids.drop(1).toSet() + id && f.count() == 101)
            repeat(3) { check(runCatching { f.admit(store) }.isFailure && f.count() == 101) }
            store.save(f.owner, id, f.row(id, 999)); f.admit(); check(f.count() == 100)
            check(runCatching { store.save(f.owner, old, f.row(old)) }.isFailure)
            check(store.read(UUID.randomUUID().toString(), id) == null)
        }
        fixture().use { f ->
            val store = ConversationStore(f.root); val id = UUID.randomUUID().toString()
            check(runCatching { store.admit(f.owner, id, f.row(id), f.ids.toSet()) }.exceptionOrNull() is nodellm.core.QueueFull)
            check(f.selected() == f.ids.toSet()); f.originals()
        }
        return mapOf("admissionIoFaults" to io, "simulatedCommitBoundaries" to boundaries, "recoveryIoFaults" to recovery,
            "actualRenameFailure" to true, "boundedDeferredCleanup" to true, "activeIdsProtected" to true,
            "foreignOwnerIsolated" to true, "latestIndependentBytesPreserved" to true, "noLateResurrection" to true)
    }
}
