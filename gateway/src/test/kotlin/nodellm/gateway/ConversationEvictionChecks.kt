package nodellm.gateway

fun main() {
    // The store keeps 100 terminal runs per user: the 101st admission evicts the oldest journal.
    ConversationFixture().use { f ->
        val ids = (0 until 101).map { f.terminal(f.submit()).get("id").asString }
        check(f.conversations.list(f.first).size == 100) { "Retained runs must stay at 100" }
        val evicted = runCatching { f.conversations.previous(f.first, ids.first()) }.exceptionOrNull()
        check(evicted is ConversationExpired) { "An evicted journal must be a typed expiry, not ${evicted?.javaClass?.name}" }
        check(f.conversations.previous(f.first, ids[1]).isNotEmpty()) { "The newest 100 journals stay readable" }
        check(f.conversations.previous(f.first, ids.last()).isNotEmpty())
    }
    println("Conversation eviction checks passed: oldest of 101 journals expires as ConversationExpired, newest 100 stay readable")
}
