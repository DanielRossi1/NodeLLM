package nodellm.gateway

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Many threads race for the per-user slots at once: exactly the limit is granted, and a release frees one again. */
private fun racingAcquires() {
    val slots = VoiceTurnSlots(VoiceRoutes.MAXIMUM_PER_USER)
    val pool = Executors.newFixedThreadPool(32)
    val start = CountDownLatch(1)
    val granted = AtomicInteger()
    repeat(256) {
        pool.execute {
            start.await()
            if (slots.tryAcquire("user-a")) granted.incrementAndGet()
        }
    }
    start.countDown()
    pool.shutdown()
    check(pool.awaitTermination(30, TimeUnit.SECONDS)) { "the racing acquires finish" }
    check(granted.get() == VoiceRoutes.MAXIMUM_PER_USER) { "exactly ${VoiceRoutes.MAXIMUM_PER_USER} slots granted, got ${granted.get()}" }
    check(!slots.tryAcquire("user-a")) { "a full user gets no more slots" }
    check(slots.tryAcquire("user-b")) { "limits are per user" }
    slots.release("user-a")
    check(slots.tryAcquire("user-a") && !slots.tryAcquire("user-a")) { "a release frees exactly one slot" }
    slots.release("user-a"); slots.release("user-a"); slots.release("user-a")
    check(slots.tryAcquire("user-a") && slots.tryAcquire("user-a") && !slots.tryAcquire("user-a")) { "extra releases do not grant more than the limit" }
}

fun main() {
    racingAcquires()
    println("VoiceTurnSlotsChecks OK")
}
