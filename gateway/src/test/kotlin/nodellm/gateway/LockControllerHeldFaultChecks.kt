package nodellm.gateway

/** Regression (18 October): regression for the V16 fix — a lock whose `held` getter throws must
 *  not stop the controller from acquiring or releasing the other locks, and the fault is reported. */
private class HeldFaultLock(private val failHeld: Boolean) : WorkLock {
    private var state = false
    var acquires = 0; var releases = 0
    override val held: Boolean get() { if (failHeld) error("held unavailable"); return state }
    override fun acquire() { acquires++; state = true }
    override fun release() { releases++; state = false }
}

fun main() {
    val broken = HeldFaultLock(failHeld = true); val healthy = HeldFaultLock(failHeld = false); val cpu = HeldFaultLock(failHeld = false)
    val controller = LockController(listOf(cpu), listOf(broken, healthy))
    val serving = controller.apply(NodeWork.Locks(cpu = true, wifi = true))
    check(serving.size == 1 && healthy.acquires == 1 && cpu.acquires == 1 && broken.acquires == 0) { "serving: $serving" }
    val idle = controller.apply(NodeWork.Locks(cpu = false, wifi = false))
    check(idle.size == 1 && healthy.releases == 1 && cpu.releases == 1) { "idle: $idle" }
    controller.apply(NodeWork.Locks(cpu = true, wifi = true)); controller.close()
    check(healthy.releases == 2 && cpu.releases == 2 && healthy.acquires == 2) { "close must release the healthy locks" }
    check(controller.apply(NodeWork.Locks(cpu = true, wifi = true)).isEmpty() && healthy.acquires == 2) { "no acquire after close" }
    println("Lock controller held-fault checks passed: a throwing held getter is reported and never blocks the other locks")
}
