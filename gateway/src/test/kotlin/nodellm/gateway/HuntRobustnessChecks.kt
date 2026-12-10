package nodellm.gateway

import nodellm.core.*
import java.util.UUID

/**
 * Hunt items 15, 16 and 20. The saved snapshot never exceeds the store cap and keeps the newest messages with a dropped-count marker;
 * a waiter whose output was cleared gets an empty terminal update; a stale PENDING admission receipt expires.
 */
fun main() {
    val id = UUID.randomUUID().toString()
    val transcript = List(40) { if (it % 2 == 0) ChatMessage("assistant", "block $it " + "x".repeat(30_000)) else ChatMessage("tool", "block $it " + "x".repeat(30_000), "c$it", "code.run") }
    val view = mapOf("id" to id, "state" to "COMPLETED", "output" to "done", "transcript" to transcript, "reasoning" to List(8) { "r".repeat(16_384) })
    val bounded = SnapshotBound.bound(view)
    @Suppress("UNCHECKED_CAST") val kept = bounded["transcript"] as List<ChatMessage>
    check(kept.last() == transcript.last() && kept.size < transcript.size) { "the newest messages were not kept (${kept.size})" }
    check(kept.first().content.startsWith("[") && kept.first().content.contains("earlier messages")) { "no dropped-count marker" }
    check(kept.drop(1).first().role != "tool") { "an orphan tool result leads the saved window" }
    ConversationStore().admit("owner", id, bounded, emptySet())
    check(SnapshotBound.bound(mapOf("id" to id, "state" to "RUNNING", "transcript" to transcript.take(2))).get("transcript") == transcript.take(2)) { "a small snapshot changed" }

    ConversationFixture().use { fixture ->
        val job = fixture.jobs.submit(fixture.first, GenerationRequest(listOf(ChatMessage("user", "hi")), "fixture", GenerationParameters(64, 0.0)))
        awaitConversationCheck { fixture.jobs.awaitUpdate(fixture.first, job.id, 0, 0)?.state == JobState.COMPLETED }
        val update = fixture.jobs.awaitUpdate(fixture.first, job.id, 10_000, 0)
        check(update != null && update.text.isEmpty() && update.state == JobState.COMPLETED) { "an offset past the output did not close: $update" }
    }

    var now = 0L
    val receipts = AdmissionReceipts(clock = { now }, ttl = 3_600_000, pendingTtl = 600_000)
    val owner = Identity("u", "c", Role.USER, setOf("inference:submit"))
    check(receipts.reserve(owner, "token-1", "/api/jobs") == null) { "reserve" }
    now = 300_000
    check(receipts.read(owner, "token-1").status == 202) { "a fresh PENDING receipt must stay pending" }
    now = 700_000
    check(receipts.read(owner, "token-1").status == 404) { "a stale PENDING receipt never expired" }
    check(receipts.reserve(owner, "token-1", "/api/jobs")?.status == 409) { "an expired dispatch must stay a duplicate, never be re-dispatched" }
    println("Hunt robustness checks passed: bounded snapshots, empty terminal update past the output, stale PENDING receipts expire")
}
