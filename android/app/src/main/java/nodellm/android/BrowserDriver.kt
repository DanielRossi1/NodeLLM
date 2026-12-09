package nodellm.android

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.webkit.CookieManager
import android.webkit.WebStorage
import android.webkit.WebView
import nodellm.gateway.BrowserHistory

/** Outcome of one browser command: the snapshot JSON (and preview) or an actionable error message. */
class BrowserResult(val json: String?, val thumbnail: String?, val error: String?)

/** Runs browser commands on the process main thread. One command at a time; each ends when the page has been quiet for [QUIET_MS]. */
class BrowserDriver(context: Context, fetcher: BrowserFetcher) {
    private val handler = Handler(Looper.getMainLooper())
    @Volatile private var aborted = false
    @Volatile private var redirecting = false
    private var loading = false; private var activity = 0L; private var dead = false
    private val intercept = BrowserIntercept(fetcher, { aborted }) { target -> redirecting = true; handler.post { web.loadUrl(target) } }
    private val web: WebView = BrowserWebView.create(context, intercept, { loading = it; activity = SystemClock.uptimeMillis(); if (it) redirecting = false }, { dead = true })
    private val history = BrowserHistory()
    private var pending: ((BrowserResult) -> Unit)? = null

    private fun fail(message: String) = BrowserResult(null, null, message)
    private fun begin(done: (BrowserResult) -> Unit): Boolean {
        if (dead) { done(fail("The browser engine stopped. Call browser.close, then browser.open again.")); return false }
        if (pending != null) { done(fail("The browser is busy with another action.")); return false }
        pending = done; aborted = false; activity = SystemClock.uptimeMillis(); return true
    }
    private fun finish(result: BrowserResult) { val callback = pending; pending = null; callback?.invoke(result) }

    fun open(url: String, done: (BrowserResult) -> Unit) { if (!begin(done)) return; intercept.reset(); loading = true; web.loadUrl(url); settle(OPEN_MILLIS, true) }
    fun read(done: (BrowserResult) -> Unit) { if (begin(done)) snapshot(false) }
    fun back(done: (BrowserResult) -> Unit) {
        if (!begin(done)) return
        val earlier = history.back() ?: return finish(fail("There is no earlier page."))
        intercept.reset(); loading = true; web.loadUrl(earlier); settle(ACTION_MILLIS, true)
    }
    fun click(id: Int, done: (BrowserResult) -> Unit) = act(id, BrowserPageScript.click(id), done)
    fun type(id: Int, text: String, submit: Boolean, done: (BrowserResult) -> Unit) = act(id, BrowserPageScript.type(id, text, submit), done)

    private fun act(id: Int, script: String, done: (BrowserResult) -> Unit) {
        if (!begin(done)) return
        web.evaluateJavascript(script) { raw ->
            when (raw.trim('"')) {
                "ok" -> { activity = SystemClock.uptimeMillis(); settle(ACTION_MILLIS, true) }
                "notinput" -> finish(fail("Element $id is not a text field or dropdown. Call browser.read to see the numbering."))
                "nooption" -> finish(fail("Element $id has no option with that text."))
                else -> finish(fail("Element $id not found. Call browser.read to refresh the numbering."))
            }
        }
    }

    /** Waits for the load to end and the page to stay quiet, then reads it; gives up waiting after [limit] and reads what is there. */
    private fun settle(limit: Long, thumb: Boolean) {
        val deadline = SystemClock.uptimeMillis() + limit
        object : Runnable { override fun run() {
            val now = SystemClock.uptimeMillis()
            when {
                pending == null -> Unit
                aborted -> finish(fail("Browser action cancelled."))
                dead -> finish(fail("The browser engine stopped. Call browser.close, then browser.open again."))
                (!loading && !redirecting && now - activity >= QUIET_MS) || now >= deadline -> snapshot(thumb)
                else -> handler.postDelayed(this, 100)
            }
        } }.run()
    }

    private fun snapshot(thumb: Boolean) {
        intercept.mainError?.let { return finish(fail(it)) }
        web.evaluateJavascript(BrowserPageScript.SNAPSHOT) { raw ->
            val json = runCatching { org.json.JSONTokener(raw).nextValue() as? String }.getOrNull()
            runCatching { org.json.JSONObject(json.orEmpty()).optString("url") }.getOrNull()?.let(history::record)
            finish(if (json == null) fail("The page has no content yet. Call browser.read again.") else BrowserResult(json, if (thumb) BrowserWebView.thumbnail(web) else null, null))
        }
    }

    /** Stops what is loading and fails the pending command, so a cancelled tool run ends promptly. */
    fun abort() { aborted = true; web.stopLoading(); finish(fail("Browser action cancelled.")) }

    /** Erases cookies, storage, cache and history, then destroys the WebView. */
    fun destroy() {
        handler.removeCallbacksAndMessages(null); pending = null
        CookieManager.getInstance().apply { removeAllCookies(null); flush() }
        WebStorage.getInstance().deleteAllData()
        history.clear(); web.apply { stopLoading(); clearCache(true); clearFormData(); clearHistory(); loadUrl("about:blank"); onPause(); destroy() }
    }
    private companion object { const val QUIET_MS = 500L; const val OPEN_MILLIS = 25_000L; const val ACTION_MILLIS = 15_000L }
}
