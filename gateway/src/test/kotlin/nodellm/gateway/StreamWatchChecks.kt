package nodellm.gateway

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Regression: abandoning a stream ran session.close() (engine cancel) on the shared timer, so one slow cancel stalled the idle
 *  checks of every other stream. The timer now only detects; the close runs on the watch pool. */
fun main() {
    val release = CountDownLatch(1); val slowStarted = CountDownLatch(1); val scheduled = AtomicBoolean(false)
    val slow = StreamWatch.every(10) {
        if (scheduled.compareAndSet(false, true)) StreamWatch.async { slowStarted.countDown(); release.await(10, TimeUnit.SECONDS) }
    }
    check(slowStarted.await(2, TimeUnit.SECONDS)) { "the blocking close started" }
    val detected = CountDownLatch(1)
    val other = StreamWatch.every(10) { detected.countDown() }
    val promptly = detected.await(1, TimeUnit.SECONDS)
    check(promptly && release.count == 1L) { "idle detection ran while a cancel was blocked: promptly=$promptly" }
    release.countDown(); slow.cancel(false); other.cancel(false)
    println("Stream watch checks passed: a blocking cancel does not delay another stream's idle detection")
}
