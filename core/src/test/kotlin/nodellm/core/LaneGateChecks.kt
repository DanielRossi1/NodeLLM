package nodellm.core

import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean

/** Regression: releasing the native engine did not wait for lanes running outside the backend monitor (use after free). */
fun main() {
    val gate = LaneGate()
    // The release waits for a running lane, which sees the cancel request and leaves first.
    val started = CountDownLatch(1); val laneDone = AtomicBoolean(false); val releasedWhileRunning = AtomicBoolean(false)
    val lane = Thread { gate.enter { started.countDown(); while (!gate.draining) Thread.sleep(2); Thread.sleep(50); laneDone.set(true) } }.apply { start() }
    started.await()
    gate.drain(5_000) { releasedWhileRunning.set(!laneDone.get()) }
    lane.join()
    check(laneDone.get() && !releasedWhileRunning.get()) { "release ran before the lane left" }
    check(gate.lanes == 0 && !gate.draining)
    // A lane that never stops: the release is refused, not forced, and the gate reopens.
    val stuck = CountDownLatch(1); val stop = CountDownLatch(1); var released = false
    val blocker = Thread { gate.enter { stuck.countDown(); stop.await() } }.apply { start() }
    stuck.await()
    val failure = runCatching { gate.drain(100) { released = true } }.exceptionOrNull()
    check(failure is IllegalStateException && !released && !gate.draining) { "$failure" }
    stop.countDown(); blocker.join()
    // A lane cannot start while the release runs.
    var refused = false
    gate.drain(100) { refused = runCatching { gate.enter { } }.exceptionOrNull() is GenerationPreempted }
    check(refused && gate.enter { 7 } == 7)
    // Nested release (load closes the previous engine) keeps lanes out until the outermost one ends.
    gate.drain(100) { gate.drain(100) { }; check(gate.draining) }
    check(!gate.draining)
    println("Lane gate checks passed: release waits for lanes, stuck lane refuses release, no lane starts during release, re-entrant")
}
