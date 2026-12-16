package nodellm.gateway

private class SetupFailure : IllegalStateException("fixture: sweep setup failed")

fun main() {
    val slot = SweepSlot()
    val failure = runCatching { slot.claim("model-a") { throw SetupFailure() } }.exceptionOrNull()
    check(failure is SetupFailure) { "a failing setup propagates its error: $failure" }
    check(slot.holder() == null) { "a failing setup releases the slot: ${slot.holder()}" }

    var setupRan = false
    check(slot.claim("model-b") { setupRan = true }) { "a second claim succeeds after a failed setup" }
    check(setupRan && slot.holder() == "model-b") { "the second setup ran under its claim: ${slot.holder()}" }

    check(!slot.claim("model-c") { error("a busy slot must not run setup") }) { "a busy slot refuses a second sweep" }
    check(slot.release() == "model-c") { "the refused model is parked for the next sweep" }
    check(slot.holder() == null && slot.release() == null) { "release clears the claim and the parked model" }
    println("Sweep slot checks passed: a failing setup releases the claim, and a busy slot parks the next sweep")
}
