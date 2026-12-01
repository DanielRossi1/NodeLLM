package nodellm.gateway

import com.google.gson.JsonParser
import java.io.IOException
import java.util.UUID

fun main() {
    // Reported failure after the commit rename is resolved against the manifest, not retried.
    RetentionFixture().use { f ->
        var commits = 0
        val files = ConversationFiles { _, step -> if (step == "committed" && ++commits == 3) throw IOException("Rename reply lost") }
        val id = f.admit(ConversationStore(f.root, files))
        check(f.ids() == f.ids.drop(1).toSet() + id)
        check(f.directory.listFiles()!!.count { it.extension == "json" } == 100)
        f.originals(setOf(f.ids.first()))
    }
    // Failure while clearing recovered intent/retirement preserves a bounded, repeatable recovery marker.
    for (committed in listOf(false, true)) for (stage in listOf("remove", "write", "sync", "rename")) RetentionFixture().use { f ->
        var commits = 0
        val id = UUID.randomUUID().toString()
        val crash = ConversationFiles { _, step -> if (step == "committed" && ++commits == if (committed) 3 else 2) throw RetentionCrash() }
        check(runCatching { f.admit(ConversationStore(f.root, crash), id) }.exceptionOrNull() is RetentionCrash)
        val expected = if (committed) f.ids.drop(1).toSet() + id else f.ids.toSet()
        val blocked = ConversationStore(f.root, ConversationFiles { name, step ->
            if (step == stage && (stage == "remove" || name == "retention.index")) throw IOException("Recovery $stage failed")
        })
        check(runCatching { f.admit(blocked) }.isFailure && f.ids() == expected)
        f.originals(if (committed && stage != "remove") setOf(f.ids.first()) else emptySet())
        f.admit(ConversationStore(f.root))
        check(f.directory.listFiles()!!.count { it.extension == "json" } == 100)
        val recovered = JsonParser.parseString(f.directory.resolve("retention.index").readText()).asJsonObject
        check(recovered.get("pending").isJsonNull && recovered.get("retired").isJsonNull)
    }
    // No partial overwrite of an updated retained record while an older admission rolls back.
    RetentionFixture().use { f ->
        val stable = f.ids.last(); val pending = UUID.randomUUID().toString()
        var commits = 0
        val crashing = ConversationStore(f.root, ConversationFiles { _, stage -> if (stage == "committed" && ++commits == 2) throw RetentionCrash() })
        check(runCatching { f.admit(crashing, pending) }.isFailure)
        val restored = ConversationStore(f.root)
        restored.save(f.owner, stable, f.row(stable, 900))
        val saved = f.directory.resolve("$stable.json").readBytes()
        f.admit(restored)
        check(f.directory.resolve("$stable.json").readBytes().contentEquals(saved) && restored.read(f.owner, pending) == null)
    }
    println("Retention recovery passed: observed commit after lost reply, 8 recovery I/O faults, idempotent pending/retired cleanup, newest bytes preserved")
}
