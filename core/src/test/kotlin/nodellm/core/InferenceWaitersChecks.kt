package nodellm.core

/** Waiting calls are counted from before the monitor is requested, so a warm-up sees a request that is still queued. */
fun main() {
    val waiters = InferenceWaiters()
    val lock = Any()
    check(!waiters.waiting) { "no call means no waiter" }
    val seen = waiters.counted(lock) { waiters.waiting }
    check(seen) { "a call is counted while it holds the lock" }
    check(!waiters.waiting) { "the count returns to zero after the call" }

    val failed = runCatching { waiters.counted(lock) { error("refused") } }
    check(failed.isFailure && !waiters.waiting) { "a failed call releases its count" }

    // A caller queued behind a holder is visible before it gets the monitor.
    val holder = Thread { synchronized(lock) { Thread.sleep(300) } }
    holder.start(); Thread.sleep(50)
    val queued = Thread { waiters.counted(lock) { } }
    queued.start(); Thread.sleep(50)
    check(waiters.waiting) { "a call queued behind the monitor is counted" }
    holder.join(); queued.join()
    check(!waiters.waiting) { "the queued call leaves the count when it finishes" }
    println("Inference waiter checks passed: calls are counted from before the monitor, and released on failure")
}
