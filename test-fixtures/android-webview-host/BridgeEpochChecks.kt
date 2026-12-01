package nodellm.android

/** Bridge generations: a renderer replacement invalidates the replies of the dead page before the new page attaches. */
fun main() {
    val epoch = BridgeEpoch()
    val first = epoch.advance()
    check(epoch.isCurrent(first) && epoch.current() == first) { "the first page owns the channel" }
    val replacement = epoch.advance()
    check(!epoch.isCurrent(first)) { "in-flight replies for the dead renderer must be dropped" }
    check(epoch.isCurrent(replacement)) { "the replacement page owns the channel after its attach" }
    println("Bridge epoch checks passed: renderer replacement drops replies from the dead page.")
}
