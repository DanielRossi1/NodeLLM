package nodellm.gateway

/** One item of a page in reading order: plain text (id 0) or a numbered interactive element (link, button, input, select, checkbox). */
data class BrowserEntry(val kind: String, val id: Int, val text: String)

/** The page as the engine saw it. [thumbnail] is a small JPEG data URL for the user's card only; it never reaches the model. */
data class BrowserSnapshot(val url: String, val title: String, val entries: List<BrowserEntry>, val thumbnail: String? = null)

/** An engine failure whose message is safe and useful to show the model and the user. */
class BrowserFailure(message: String) : RuntimeException(message), ClientSafeFailure {
    override val clientMessage: String get() = message ?: "Browser failed."
}

/**
 * The platform adapter behind the browser tools (Android: an offscreen WebView in the :browser process; host tests: a fake).
 * Every call blocks, polls [cancelled] and throws [BrowserFailure] on refusal. [close] ends the session and erases its profile.
 * All network access of the pages goes through the node's controlled fetch path; the engine never exposes app data to a page.
 */
interface BrowserEngine : AutoCloseable {
    fun open(url: String, cancelled: () -> Boolean): BrowserSnapshot
    fun read(cancelled: () -> Boolean): BrowserSnapshot
    fun click(id: Int, cancelled: () -> Boolean): BrowserSnapshot
    fun type(id: Int, text: String, submit: Boolean, cancelled: () -> Boolean): BrowserSnapshot
    fun back(cancelled: () -> Boolean): BrowserSnapshot
}

/** Per-session budgets. Defaults are for a phone: one WebView process is expensive. */
data class BrowserLimits(val pages: Int = 10, val actions: Int = 40, val totalMillis: Long = 300_000, val idleMillis: Long = 180_000)
