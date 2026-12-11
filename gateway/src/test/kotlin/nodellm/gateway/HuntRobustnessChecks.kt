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

    // Hunt item 9: blank clears (never "configured" with an empty vault); invalid tokens fail up front with the reason.
    check(McpToken.parse("  ") == null && McpToken.parse(" abcdefgh ") == "abcdefgh")
    check(listOf("short", "x".repeat(513), "has space inside").all { runCatching { McpToken.parse(it) }.exceptionOrNull()?.message?.contains("MCP token") == true }) { "invalid tokens need a specific error" }
    val slots = mutableMapOf<String, String>()
    val vault = object : SecretVault {
        override fun read(slot: String) = slots[slot]
        override fun save(slot: String, secret: String) { if (secret.isBlank()) slots.remove(slot) else slots[slot] = secret }
    }
    val registry = McpServers(null, vault); val added = registry.add("blank", "https://mcp.example/mcp", "   ")
    check(!added.hasToken && slots.isEmpty()) { "a blank token must not count as configured" }
    check(registry.update(added.id, null, null, "token-12345").hasToken && !registry.update(added.id, null, null, "").hasToken && slots.isEmpty())
    check(runCatching { registry.update(added.id, null, null, "abc") }.isFailure && !registry.list().single().hasToken) { "a short token must leave the registry unchanged" }

    // Hunt item 8: addresses are recomputed only after the TTL; static bytes are loaded once and stay bounded.
    var tick = 0L; var computed = 0
    val addresses = TtlValue(1000, { tick }) { computed++; listOf("a") }
    addresses.get(); addresses.get(); tick = 999; addresses.get(); check(computed == 1) { "recomputed inside the TTL" }
    tick = 1000; addresses.get(); check(computed == 2) { "not refreshed after the TTL" }
    val assets = AssetCache(maximumBytes = 100, maximumEntryBytes = 60); var loads = 0
    check(assets.read("a") { loads++; ByteArray(40) }.size == 40 && assets.read("a") { loads++; ByteArray(1) }.size == 40 && loads == 1)
    assets.read("b") { ByteArray(40) }; assets.read("c") { ByteArray(40) }; check(assets.get("a") == null && assets.get("c") != null) { "least recently used entry must be evicted" }
    check(assets.read("big") { ByteArray(61) }.size == 61 && assets.get("big") == null) { "oversized entries stay uncached" }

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
