package nodellm.android

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import nodellm.gateway.*

/**
 * Drives the :browser process through [AndroidBrowserEngine] against a loopback fixture (reachable only as fixture.test in
 * a debuggable build): read/click/type/back, redirect, POST refusal, private-address denial, worker WebSocket refusal,
 * cookie isolation from the app WebView, data erased at close, cancellation. Test APK only.
 */
object BrowserSmoke {
    private const val APP_COOKIE = "appcookie=secret"
    private fun onMain(block: () -> Unit) { val done = CountDownLatch(1); Handler(Looper.getMainLooper()).post { block(); done.countDown() }; check(done.await(10, TimeUnit.SECONDS)) }
    private fun text(page: BrowserSnapshot) = page.entries.joinToString("\n") { it.text }
    private fun id(page: BrowserSnapshot, kind: String, label: String) = page.entries.first { it.kind == kind && label in it.text }.id
    private fun denied(engine: BrowserEngine, url: String) = runCatching { engine.open(url) { false } }.exceptionOrNull()?.takeIf { it is BrowserFailure }?.message.orEmpty()

    fun check(context: Context): Map<String, Any> {
        val report = linkedMapOf<String, Any>()
        BrowserFixture().use { fixture ->
            onMain { CookieManager.getInstance().apply { setAcceptCookie(true); setCookie("https://fixture.test/", APP_COOKIE); flush() } }
            val engine = AndroidBrowserEngine(context, fixture.port); val never = { false }
            try {
                val home = engine.open("https://fixture.test/", never)
                check(home.title == "Fixture" && "Hello fixture" in text(home) && "Caffè ☕ text inline run." in text(home)) { "read: ${text(home)}" }
                check("cookie-before:[]" in text(home) && APP_COOKIE !in text(home)) { "the page must not see the app cookie: ${text(home)}" }
                check(home.entries.map { it.kind }.containsAll(listOf("link", "input", "button")))
                report["read"] = true
                val next = engine.click(id(home, "link", "Next page"), never)
                check("Second page" in text(next) && next.url.endsWith("/next")); report["click"] = true
                val back = engine.back(never); check("Hello fixture" in text(back)); report["back"] = true
                val results = engine.type(id(back, "input", "Search"), "red shoes", true, never)
                check("Results for red shoes" in text(results) && results.url.contains("q=red")) { "type+submit: ${text(results)}" }; report["typeSubmit"] = true
                check(engine.open("https://fixture.test/redirect", never).url.endsWith("/next")); report["redirect"] = true
                val again = engine.open("https://fixture.test/", never)
                check("cookie-before:[sess=1]" in text(again)) { "cookies persist inside a session: ${text(again)}" }
                Thread.sleep(500); check(fixture.upgrades == 0) { "a worker WebSocket reached the server" }; report["webSocketBlocked"] = true
                runCatching { engine.click(id(again, "button", "Send post"), never) }
                check(fixture.requests.none { it.startsWith("POST") }) { "POST reached the server: ${fixture.requests}" }; report["postRefused"] = true
                val swPage = engine.open("https://fixture.test/sw", never)
                check("sw:blocked" in text(swPage)) { "service worker registration must be neutralised: ${text(swPage)}" }; report["serviceWorkerBlocked"] = true
                val xhtmlError = denied(engine, "https://fixture.test/xhtml")
                check(xhtmlError.contains("Blocked")) { "non-HTML main documents are refused: $xhtmlError" }
                Thread.sleep(500); check(fixture.upgrades == 0) { "a WebSocket reached the server from SW/XHTML" }; report["xhtmlBlocked"] = true
                for (url in listOf("https://" + listOf("192", "168", "1", "1").joinToString(".") + "/", "https://127.0.0.1:${fixture.port}/", "https://localhost/", "https://nodellm.local/", "http://fixture.test/"))
                    check(denied(engine, url).isNotEmpty()) { "$url must be refused" }
                check(fixture.requests.none { it.contains("168") }); report["egressDenied"] = true
                check(runCatching { engine.click(9999, never) }.exceptionOrNull()?.message.orEmpty().contains("not found")); report["missingElement"] = true
                var stop = false; val started = System.nanoTime()
                Thread { Thread.sleep(600); stop = true }.start()
                check(runCatching { engine.open("https://fixture.test/slow", { stop }) }.exceptionOrNull() is BrowserFailure && (System.nanoTime() - started) / 1_000_000 < 8000) { "cancel" }; report["cancelled"] = true
            } finally { engine.close() }
            onMain { check(CookieManager.getInstance().getCookie("https://fixture.test/") == APP_COOKIE) { "the app WebView cookies changed: ${CookieManager.getInstance().getCookie("https://fixture.test/")}" } }
            val fresh = AndroidBrowserEngine(context, fixture.port)
            try { check("cookie-before:[]" in text(fresh.open("https://fixture.test/") { false })) { "a new session starts with an empty profile" }; report["freshProfile"] = true }
            finally { fresh.close() }
            onMain { CookieManager.getInstance().removeAllCookies(null) }
            report["cookieIsolation"] = true
        }
        return report
    }
}
