package nodellm.gateway

/** The runtime may keep a KV prefix only for the user who made it: the job engine sets the owner from the identity. */
fun main() {
    ConversationFixture().use { fixture ->
        fixture.terminal(fixture.submit(fixture.first)); fixture.terminal(fixture.submit(fixture.other), fixture.other)
        val owners = fixture.turns.map { it.second.cacheOwner }.distinct()
        check(owners.size == 2 && PromptCacheOwner.of(fixture.first) in owners && PromptCacheOwner.of(fixture.other) in owners) { owners.toString() }
        check(owners.all { it.length == 64 && fixture.first.userId !in it }) { "the owner is an opaque digest" }
        check(fixture.turns.filter { it.second.cacheOwner == PromptCacheOwner.of(fixture.first) }.size >= 2) { "every step of one run shares the owner" }
    }
    check(runCatching { nodellm.core.GenerationParameters(cacheOwner = "x".repeat(129)) }.isFailure)
    println("Prompt cache owner checks passed: one opaque owner per user, shared by the steps of a run, bounded")
}
