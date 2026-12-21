package nodellm.gateway

import java.util.concurrent.atomic.AtomicBoolean

/** One run at a time; a waiting run can be cancelled without ever holding the slot; release hands the slot to the next. */
fun main() {
    val slot = SandboxSlot()
    check(slot.acquire { false })
    val cancel = AtomicBoolean(false)
    val waiter = Thread { check(!slot.acquire { cancel.get() }) { "a cancelled wait must not hold the slot" } }.apply { start() }
    Thread.sleep(120); check(waiter.isAlive) { "a second run waits while the first holds the slot" }
    cancel.set(true); waiter.join(2_000); check(!waiter.isAlive)
    var got = false
    val next = Thread { got = slot.acquire { false } }.apply { start() }
    Thread.sleep(120); check(!got)
    slot.release(); next.join(2_000); check(got) { "release hands the slot to the waiting run" }
    slot.release()
    check(slot.acquire { false }) { "the slot is reusable after every release" }
    println("Sandbox slot checks passed: exclusive, cancellable wait, hand-over")
}
