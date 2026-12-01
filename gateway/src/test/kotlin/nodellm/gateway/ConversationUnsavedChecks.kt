package nodellm.gateway

/** Regression (23 November): when the terminal write fails, the owner still sees the final state with a persistence flag
 *  instead of the pre-terminal state held until restart. Progress writes keep their normal behaviour. */
fun main() {
    val store = ConversationStore()
    var failures = 0
    ConversationFixture(store = store, writer = { user, id, data ->
        if (data["state"] == "COMPLETED") { failures++; throw java.io.IOException("disk full (fixture)") }
        store.save(user, id, data)
    }).use { fixture ->
        val id = fixture.submit(tools = emptyList())
        val result = fixture.terminal(id)
        check(failures == 1) { "the terminal write was not attempted: $failures" }
        check(result["state"].asString == "COMPLETED") { "the final state was held: ${result["state"]}" }
        check(result["persistenceError"]?.asString == ConversationRun.UNSAVED_RESULT) { "no persistence flag: $result" }
        check(fixture.result(id)?.get("persistenceError") != null) { "flag not kept on re-read" }
        check(store.read(fixture.first.userId, id)?.get("state")?.asString != "COMPLETED") { "the file must not claim a save that failed" }
    }
    println("Conversation unsaved checks passed: a failed terminal write publishes the final state with the persistence flag")
}
