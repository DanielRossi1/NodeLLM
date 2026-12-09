package nodellm.gateway

/** The back stack must not depend on the WebView: open, click, reread, back, redirect and limit behaviour. */
fun main() {
    val h = BrowserHistory(limit = 3)
    check(h.back() == null) { "empty history" }
    h.record("https://a.test/"); check(h.back() == null) { "a single page has no earlier page" }
    h.record("https://a.test/"); h.record("https://a.test/next"); h.record("https://a.test/next")
    check(h.back() == "https://a.test/") { "back after a click" }
    h.record("https://a.test/"); check(h.back() == null) { "reloading the page reached by back must not duplicate it" }
    h.record("https://a.test/1"); h.record("https://a.test/2"); h.record("https://a.test/3")
    check(h.back() == "https://a.test/2" && h.back() == "https://a.test/1" && h.back() == null) { "limit drops the oldest" }
    h.record("https://a.test/x"); h.clear(); check(h.back() == null)
    println("BrowserHistoryChecks OK")
}
