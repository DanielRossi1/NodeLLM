package nodellm.gateway

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Regression (23 November): a terminal state is shown only after its file is written. The writer blocks the COMPLETED
 *  write; result() and list() must still show the pre-terminal state, and the final state appears once the write completes. */
fun main() {
    val store = ConversationStore()
    val entered = CountDownLatch(1)
    val release = CountDownLatch(1)
    ConversationFixture(store = store, writer = { user, id, data ->
        if (data["state"] == "COMPLETED") { entered.countDown(); check(release.await(10, TimeUnit.SECONDS)) { "write gate timed out" } }
        store.save(user, id, data)
    }).use { fixture ->
        val id = fixture.submit(tools = emptyList())
        try {
            check(entered.await(10, TimeUnit.SECONDS)) { "the run never reached its terminal write" }
            val shown = fixture.result(id)!!["state"].asString
            check(shown !in ConversationRun.terminalStates) { "result() showed terminal state $shown before its write" }
            val listed = fixture.conversations.list(fixture.first).map { it as Map<*, *> }.single { it["id"] == id }
            check(listed["state"] !in ConversationRun.terminalStates) { "list() showed a terminal state before its write" }
        } finally { release.countDown() }
        check(fixture.terminal(id)["state"].asString == "COMPLETED") { "the run completes after the gate opens" }
        check(store.read(fixture.first.userId, id)?.get("state")?.asString == "COMPLETED") { "file holds the final state" }
    }
    println("Conversation publish checks passed: terminal states are shown only after their write")
}
