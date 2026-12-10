package nodellm.core

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

private fun waitFor(what: String, condition: () -> Boolean) {
    val deadline = System.nanoTime() + 5_000_000_000L
    while (!condition()) { check(System.nanoTime() < deadline) { "Timed out: $what" }; Thread.sleep(5) }
}

/** Key registry persistence: usage counters are coalesced and written off the monitor, lifecycle changes stay synchronous. */
fun main() {
    val master = Identity("master", "native", Role.MASTER, emptySet())
    // 1. Many reserve/settle calls write nothing until the window ends or flush; lifecycle writes stay synchronous.
    val writes = AtomicInteger()
    var saved = emptyList<KeyRecord>()
    val keys = KeyRegistry(persist = { saved = it; writes.incrementAndGet() }, coalesceMillis = 60_000)
    val issued = keys.issue(master, Channel.NATIVE, "anna", Scopes.user)
    check(writes.get() == 1) { "issue is written before it returns" }
    val anna = keys.authenticate(issued.secret)!!
    repeat(5) { keys.reserve(anna, 10).finish(GenerationOutcome(FinishReason.STOP, 4, 6)) }
    check(writes.get() == 1) { "reserve and settle must not write to disk one by one: ${writes.get()}" }
    keys.flush()
    check(writes.get() == 2 && saved.single().settings!!.requestCount == 5L && saved.single().settings!!.completionTokens == 30L)
    keys.flush(); check(writes.get() == 2) { "nothing pending, nothing written" }
    keys.reserve(anna, 10)
    keys.revoke(master, Channel.NATIVE, issued.id)
    check(writes.get() == 3 && saved.single().settings!!.revokedAt > 0 && saved.single().settings!!.requestCount == 6L) { "a revoke is durable at once and carries the counters" }
    keys.flush(); check(writes.get() == 3) { "the synchronous write already covered the pending counters" }

    // 2. The coalescing window ends by itself, and a failing disk never fails a reserve.
    val timed = AtomicInteger(); var failing = false
    val auto = KeyRegistry(persist = { if (failing) error("disk full"); timed.incrementAndGet() }, coalesceMillis = 30)
    val bruno = auto.authenticate(auto.issue(master, Channel.NATIVE, "bruno", Scopes.user).secret)!!
    auto.reserve(bruno, 5); waitFor("coalesced write") { timed.get() == 2 }
    failing = true; auto.reserve(bruno, 5).finish(null); Thread.sleep(100)
    check(auto.details(master, Channel.NATIVE).single().second.requestCount == 2L) { "memory stays authoritative when the write fails" }

    // 3. Disk IO is neither on the reserve call nor under the registry monitor.
    val entered = CountDownLatch(1); val release = CountDownLatch(1); var armed = false
    val slow = KeyRegistry(persist = { if (armed) { entered.countDown(); release.await(10, TimeUnit.SECONDS) } }, coalesceMillis = 10)
    val secret = slow.issue(master, Channel.NATIVE, "carla", Scopes.user).secret
    val carla = slow.authenticate(secret)!!
    armed = true
    val reserver = Thread { slow.reserve(carla, 5).finish(null) }.also { it.start() }
    reserver.join(2_000); check(!reserver.isAlive) { "reserve/settle must not wait for the disk" }
    check(entered.await(5, TimeUnit.SECONDS)) { "the asynchronous write started" }
    val reader = Thread { check(slow.authenticate(secret) == carla); slow.inspect(secret) }.also { it.start() }
    reader.join(2_000); check(!reader.isAlive) { "authenticate/inspect must not wait for a running disk write" }
    release.countDown()
    println("Key coalescing checks passed: no per-call writes, synchronous lifecycle, timed flush, failing disk, off-monitor IO")
}
