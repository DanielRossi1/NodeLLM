package nodellm.gateway

/**
 * The pages a browser session has shown, kept by the node rather than by the WebView: pages are served through the request
 * interceptor and navigated by scripted clicks without a user gesture, which the WebView may not record as history entries.
 * [record] is called with the address of every page read; [back] drops the current page and returns the one to load.
 */
class BrowserHistory(private val limit: Int = 50) {
    private val pages = ArrayDeque<String>()

    fun record(url: String) {
        if (url.isEmpty() || pages.lastOrNull() == url) return
        pages.addLast(url); if (pages.size > limit) pages.removeFirst()
    }

    /** The earlier page's address, which becomes the current one, or null when there is none. */
    fun back(): String? { if (pages.size < 2) return null; pages.removeLast(); return pages.last() }

    fun clear() = pages.clear()
}
