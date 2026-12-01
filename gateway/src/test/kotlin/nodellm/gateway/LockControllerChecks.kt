package nodellm.gateway

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Regression (18 October): lock lifecycle after reviews 18:30/18:35 — no acquire after close,
 *  an update already inside acquire finishes before close releases, each lock acquired and released independently. */
private class FakeLock(private val gate: CountDownLatch? = null, private val entered: CountDownLatch? = null,
                       private val failRelease: Boolean = false, private var failAcquires: Int = 0) : WorkLock {
    @Volatile override var held = false
    @Volatile var acquires = 0; @Volatile var attempts = 0; @Volatile var releases = 0
    override fun acquire() { entered?.countDown(); gate?.await(); attempts++; if (failAcquires-- > 0) error("acquire failed"); acquires++; held = true }
    override fun release() { releases++; if (failRelease) error("release failed"); held = false }
}

fun main() {
    // 1. Normal policy: CPU renewed on every busy apply and released when idle; Wi-Fi acquired once while serving.
    FakeLock().let { cpu -> val wifi = FakeLock(); val controller = LockController(listOf(cpu), listOf(wifi))
        controller.apply(NodeWork.Locks(cpu = true, wifi = true)); controller.apply(NodeWork.Locks(cpu = true, wifi = true))
        check(cpu.acquires == 2 && cpu.held && wifi.acquires == 1 && wifi.held)
        controller.apply(NodeWork.Locks(cpu = false, wifi = true)); check(!cpu.held && cpu.releases == 1 && wifi.held)
        controller.apply(NodeWork.Locks(cpu = false, wifi = false)); check(!wifi.held && wifi.releases == 1)
        controller.apply(NodeWork.Locks(cpu = false, wifi = false)); check(cpu.releases == 1 && wifi.releases == 1) { "nothing released twice" }
    }
    // 2. The race found in review: an update is inside acquire when close starts. Close must wait, then release both.
    val gate = CountDownLatch(1); val entered = CountDownLatch(1)
    val cpu = FakeLock(gate, entered); val wifi = FakeLock(); val controller = LockController(listOf(cpu), listOf(wifi))
    val update = Thread { controller.apply(NodeWork.Locks(cpu = true, wifi = true)) }.apply { start() }
    check(entered.await(5, TimeUnit.SECONDS)) { "update never reached acquire" }        // ordering fixed by the latch
    val closed = CountDownLatch(1); val closer = Thread { controller.close(); closed.countDown() }.apply { start() }
    check(!closed.await(200, TimeUnit.MILLISECONDS)) { "close returned while an update was acquiring" }
    gate.countDown(); update.join(5_000); closer.join(5_000)
    check(!update.isAlive && !closer.isAlive && closed.count == 0L)
    check(!cpu.held && !wifi.held && cpu.acquires == 1 && wifi.acquires == 1) { "locks left held after close: cpu=${cpu.held} wifi=${wifi.held}" }
    // 3. Signals sampled before close but applied after: zero acquires.
    controller.apply(NodeWork.Locks(cpu = true, wifi = true)); controller.apply(NodeWork.Locks(cpu = true, wifi = true))
    check(cpu.acquires == 1 && wifi.acquires == 1 && !cpu.held && !wifi.held) { "acquired after close" }
    // 4. One failing release never keeps the other lock held, and close still ends the controller.
    val failing = FakeLock(failRelease = true); val other = FakeLock(); val robust = LockController(listOf(failing), listOf(other))
    robust.apply(NodeWork.Locks(cpu = true, wifi = true)); robust.close()
    check(failing.releases == 1 && !other.held && other.releases == 1)
    robust.apply(NodeWork.Locks(cpu = true, wifi = true)); check(failing.acquires == 1 && other.acquires == 1) { "closed even after a failing release" }
    // 5. Review 18:35: two Wi-Fi locks, the first acquired and the second failing. The failure is reported, the next apply
    //    retries ONLY the missing lock, and close releases each one even when another release throws.
    val first = FakeLock(failRelease = true); val second = FakeLock(failAcquires = 1); val idleCpu = FakeLock()
    val pair = LockController(listOf(idleCpu), listOf(first, second))
    val failures = pair.apply(NodeWork.Locks(cpu = false, wifi = true))
    check(failures.size == 1 && first.held && !second.held) { "first acquire must survive the second failing: $failures" }
    check(pair.apply(NodeWork.Locks(cpu = false, wifi = true)).isEmpty())
    check(first.attempts == 1 && second.attempts == 2 && first.held && second.held) { "retry must touch only the missing lock" }
    pair.close(); check(first.releases == 1 && second.releases == 1 && !second.held && idleCpu.attempts == 0)
    println("Lock controller checks passed: renewal and release, close waits for an update in acquire, no acquire after close, independent per-lock acquire/release")
}
