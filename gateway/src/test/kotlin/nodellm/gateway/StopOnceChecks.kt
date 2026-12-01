package nodellm.gateway

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** One shutdown owner; a launch failure permits another explicit request. */
fun main() {
    // Stop requested twice (notification and Status) or concurrently: exactly one stop runs.
    val once = StopOnce(); check(once.claim() && !once.claim() && !once.claim())
    // A stop that failed before the exit gives the claim back: Stop can be pressed again.
    once.release(); check(once.claim() && !once.claim())
    val concurrent = StopOnce(); val winners = AtomicInteger(); val start = CountDownLatch(1)
    val pool = Executors.newFixedThreadPool(32)
    repeat(32) { pool.execute { start.await(); if (concurrent.claim()) winners.incrementAndGet() } }
    start.countDown(); pool.shutdown(); check(pool.awaitTermination(10, TimeUnit.SECONDS) && winners.get() == 1) { "winners ${winners.get()}" }
    println("Stop once checks passed: single stop, claim given back after a failed stop, one winner under concurrency")
}
