package nodellm.gateway

import java.io.IOException
import java.util.UUID
import nodellm.core.*

fun main() {
    RetentionFixture().use { f ->
        var fail = true
        val files = ConversationFiles { name, step -> if (fail && name.endsWith(".json") && step == "rename") throw IOException("Full storage") }
        ConversationFixture(store = ConversationStore(f.root, files)).use { fixture ->
            check(runCatching { fixture.submit() }.isFailure)
            check(fixture.turns.isEmpty() && fixture.executions.get() == 0 && !fixture.conversations.busy() && fixture.jobs.idle())
            check(fixture.conversations.list(fixture.first).isEmpty())
            // History-off keeps its existing RAM-only behavior even when persistent admission is unavailable.
            val request = GenerationRequest(listOf(ChatMessage("user", "Hello")), "fixture", GenerationParameters(32))
            val off = fixture.conversations.submit(fixture.first, request, emptyList(), retained = false)["id"] as String
            check(fixture.terminal(off).get("state").asString == "COMPLETED")
            check(fixture.conversations.list(fixture.first).isEmpty() && fixture.executions.get() == 0)
            fail = false
            check(fixture.terminal(fixture.submit()).get("state").asString == "COMPLETED")
        }
        f.originals(); check(f.ids() == f.ids.toSet()) // Unrelated owner never changed.
    }
    RetentionFixture().use { f ->
        val id = UUID.randomUUID().toString()
        val store = ConversationStore(f.root)
        store.admit(f.owner, id, f.row(id) + ("state" to "QUEUED"), emptySet())
        val restored = ConversationStore(f.root)
        check(restored.read(f.owner, id)!!.get("state").asString == "INTERRUPTED")
        check(restored.read(UUID.randomUUID().toString(), id) == null)
        // Failed replacement of an existing snapshot also preserves its previous bytes.
        val before = f.directory.resolve("$id.json").readBytes()
        val broken = ConversationStore(f.root, ConversationFiles { name, step -> if (name == "$id.json" && step == "rename") throw IOException("Update failed") })
        check(runCatching { broken.save(f.owner, id, f.row(id, 500)) }.isFailure)
        check(f.directory.resolve("$id.json").readBytes().contentEquals(before))
    }
    println("Retention admission passed: no model/tool dispatch before durable commit, history-off, restart INTERRUPTED without replay, foreign owner404 and atomic update failure")
}
