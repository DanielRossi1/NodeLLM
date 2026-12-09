package nodellm.gateway

/** Host stand-in for the Android WebView engine: pages are fixtures, element ids come from the entries, egress is the real rule. */
class FakeBrowser(private val pages: Map<String, List<BrowserEntry>>) : BrowserEngine {
    var closed = false; val visited = mutableListOf<String>(); var typed = ""
    var hang = false
    private var current = ""
    private fun snap(thumb: String? = "data:image/jpeg;base64,AAAA") = BrowserSnapshot(current, "Title of $current", pages.getValue(current), thumb)
    private fun wait(cancelled: () -> Boolean) { while (hang) { if (cancelled()) throw BrowserFailure("Browser action cancelled"); Thread.sleep(2) } }
    override fun open(url: String, cancelled: () -> Boolean): BrowserSnapshot {
        wait(cancelled); BrowserEgress.check(url)
        if (url !in pages) throw BrowserFailure("Could not load the page (HTTP 404).")
        visited += url; current = url; return snap()
    }
    override fun read(cancelled: () -> Boolean) = snap(null)
    override fun click(id: Int, cancelled: () -> Boolean): BrowserSnapshot {
        val target = pages.getValue(current).firstOrNull { it.id == id } ?: throw BrowserFailure("Element $id not found. Call browser.read to refresh the numbering.")
        if (target.kind == "link") { current = target.text.substringAfter("->"); visited += current }
        return snap()
    }
    override fun type(id: Int, text: String, submit: Boolean, cancelled: () -> Boolean): BrowserSnapshot {
        if (pages.getValue(current).none { it.id == id && it.kind == "input" }) throw BrowserFailure("Element $id is not a text field.")
        typed = text; return snap()
    }
    override fun back(cancelled: () -> Boolean): BrowserSnapshot { visited.removeLast(); current = visited.last(); return snap() }
    override fun close() { closed = true }
}
