package nodellm.gateway

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** The stop watcher never outlives its call: once close returns, no repeat of the interrupt can reach the next call of the same engine. */
fun main() {
    val entered = CountDownLatch(1)
    val closeReturned = AtomicBoolean(false)
    val lateInterrupt = AtomicBoolean(false)
    val watch = StopWatch({ true }, {
        entered.countDown()
        val end = System.nanoTime() + 150_000_000L // a slow engine-side cancel (ignores interrupts), still running when the call ends
        while (System.nanoTime() < end) Thread.onSpinWait()
        if (closeReturned.get()) lateInterrupt.set(true)
    }, periodMillis = 5)
    check(entered.await(10, TimeUnit.SECONDS)) { "the watcher repeats the interrupt while a stop is requested" }
    watch.close()
    closeReturned.set(true)
    Thread.sleep(300)
    check(!lateInterrupt.get()) { "close waits for a repeat in progress" }
    println("StopWatchChecks passed")
}
