package nodellm.android

/** Renderer crash policy: up to three crashes per minute reload the page; the fourth shows the error screen until reset. */
fun main() {
    var now = 0L
    val policy = RendererCrashPolicy(maximum = 3, windowMillis = 60_000, clock = { now })
    check(policy.allowReload() && policy.allowReload() && policy.allowReload()) { "three crashes in a minute reload" }
    now = 1_000
    check(!policy.allowReload()) { "a fourth crash in a minute shows the error screen" }
    now = 61_500
    check(policy.allowReload()) { "crashes older than a minute no longer count" }
    val fresh = RendererCrashPolicy(clock = { now })
    fresh.allowReload(); fresh.allowReload(); fresh.allowReload(); check(!fresh.allowReload())
    fresh.reset()
    check(fresh.allowReload()) { "reset from the error screen allows a reload" }
    println("Renderer crash policy checks passed: three per minute reload, the fourth shows the error screen, the window slides, reset clears")
}
