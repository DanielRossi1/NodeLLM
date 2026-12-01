package nodellm.gateway

import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Regression (23 November, phone): listing waited 150-280 ms on the engine lock while a run's snapshot was serialized and synced.
 *  The list must answer while a snapshot write is blocked, and show the live state captured before that write. */
fun main() {
    val store = ConversationStore()
    val entered = CountDownLatch(1)
    val release = CountDownLatch(1)
    ConversationFixture(store = store, writer = { user, id, data ->
        if (data["state"] == "GENERATING") { entered.countDown(); check(release.await(10, TimeUnit.SECONDS)) { "write gate timed out" } }
        store.save(user, id, data)
    }).use { fixture ->
        val id = fixture.submit(tools = emptyList())
        try {
            check(entered.await(10, TimeUnit.SECONDS)) { "the run never reached its blocked write" }
            val pool = Executors.newSingleThreadExecutor { task -> Thread(task).apply { isDaemon = true } }
            try {
                val listed = pool.submit(Callable { fixture.conversations.list(fixture.first) }).get(3, TimeUnit.SECONDS)
                val entry = listed.map { it as Map<*, *> }.single { it["id"] == id }
                check(entry["state"] == "GENERATING") { "list must show the captured live state: ${entry["state"]}" }
                check("transcript" !in entry && "events" !in entry && "reasoning" !in entry) { "list omits large fields" }
            } finally { pool.shutdownNow() }
        } finally { release.countDown() }
        check(fixture.terminal(id)["state"].asString == "COMPLETED") { "the run finishes after the gate opens" }
    }
    println("Conversation list checks passed: listing does not wait for a blocked snapshot write")
}
