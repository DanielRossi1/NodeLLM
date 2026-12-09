package nodellm.core

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

private fun ticks(timer: RestartableTimer): Boolean {
    val latch = CountDownLatch(1)
    check(timer.start(1) { latch.countDown() }) { "start reports a fresh schedule" }
    return latch.await(5, TimeUnit.SECONDS)
}

fun main() {
    val timer = RestartableTimer()
    timer.execute { error("ignored while stopped") }
    timer.close()
    check(ticks(timer)) { "first start runs the task" }
    check(!timer.start(1) {}) { "a second start while running keeps the schedule" }
    timer.close()
    timer.close()
    check(timer.executor == null) { "closed timer has no executor" }
    check(ticks(timer)) { "start after close runs the task again (service restart in one process)" }
    val ran = CountDownLatch(1)
    timer.execute { ran.countDown() }
    check(ran.await(5, TimeUnit.SECONDS)) { "execute runs on the restarted timer" }
    timer.close()
    println("RestartableTimerChecks passed")
}
