package nodellm.core

/** Overlapping activity instances: visible while any instance is started. */
fun main() {
    val instances = VisibleInstances()
    check(!instances.visible) { "nothing started: not visible" }
    check(instances.started() && instances.visible)
    check(instances.started()) { "a second instance starts before the first stops" }
    check(instances.stopped() && instances.visible) { "the first instance stops late: the app is still visible through the second" }
    check(!instances.stopped() && !instances.visible) { "the last stop hides the app" }
    check(!instances.stopped() && !instances.visible) { "a stray stop never goes negative" }
    check(instances.started() && instances.visible) { "a later start works after a stray stop" }
    println("Visible instance checks passed: overlap, last stop, stray stop")
}
