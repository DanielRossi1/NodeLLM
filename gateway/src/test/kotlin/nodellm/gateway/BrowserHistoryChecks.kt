package nodellm.gateway

/** The back stack must not depend on the WebView: open, click, reread, back, redirect and limit behaviour.
 *  The on-device smoke drives the same sequence through the driver; this pins the record/back contract:
 *  a snapshot of a new page is recorded once, an identical consecutive snapshot is not, and back()
 *  walks the recorded stack (the pre-commit driver iteration failed exactly this on device). */
fun main() {
    val home = "https://fixture.test/"
    val next = "https://fixture.test/next"
    val search = "https://fixture.test/search?q=red+shoes"

    val h = BrowserHistory(limit = 3)
    check(h.back() == null) { "empty history" }
    h.record(home); check(h.back() == null) { "a single page has no earlier page" }
    h.record(home); h.record(next); h.record(next)
    check(h.back() == home) { "back after a click" }
    h.record(home); check(h.back() == null) { "reloading the page reached by back must not duplicate it" }
    h.record("https://a.test/1"); h.record("https://a.test/2"); h.record("https://a.test/3")
    check(h.back() == "https://a.test/2" && h.back() == "https://a.test/1" && h.back() == null) { "limit drops the oldest" }
    h.record("https://a.test/x"); h.clear(); check(h.back() == null)

    // The smoke sequence at full depth: open -> click -> type+submit -> redirect target -> back twice.
    val walk = BrowserHistory()
    walk.record(""); walk.record(home); walk.record(home)
    walk.record(next); walk.record(search); walk.record(next)
    check(walk.back() == search) { "back to search results" }
    check(walk.back() == next) { "back to next" }
    check(walk.back() == home) { "back to home" }
    check(walk.back() == null) { "no page before home" }
    println("BrowserHistoryChecks OK")
}
