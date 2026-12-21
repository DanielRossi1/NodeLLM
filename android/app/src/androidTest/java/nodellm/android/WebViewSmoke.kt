package nodellm.android

import android.app.Instrumentation
import android.view.ViewGroup
import android.webkit.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** DOM/bridge checks on the real provider; optionally uses the visible production activity. */
object WebViewSmoke {
    fun check(instrumentation: Instrumentation, node: NodeRuntime, activity: MainActivity? = null): Map<String, Any> {
        lateinit var web: WebView
        val errors = mutableListOf<String>()
        var channel: NativeChannel? = null
        var previousChrome: WebChromeClient? = null
        instrumentation.runOnMainSync {
            web = if (activity == null) LocalWebSurface.create(node.context, loaded = { _ -> channel?.attach() }).also { channel = NativeChannel(node, it) }
                else (activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as ViewGroup).getChildAt(0) as WebView
            previousChrome = web.webChromeClient
            check(previousChrome != null) { "Production WebView suppresses confirmation dialogs" }
            web.webChromeClient = object : WebChromeClient() {
                override fun onConsoleMessage(message: ConsoleMessage): Boolean {
                    if (message.messageLevel() == ConsoleMessage.MessageLevel.ERROR) errors += message.message()
                    return true
                }
            }
            if (activity == null) {
                val size = node.context.resources.displayMetrics
                web.layout(0, 0, size.widthPixels, size.heightPixels)
                web.loadUrl("https://nodellm.local/")
            }
        }
        fun evaluate(script: String): String {
            val result = AtomicReference<String>()
            val ready = CountDownLatch(1)
            instrumentation.runOnMainSync { web.evaluateJavascript(script) { result.set(it); ready.countDown() } }
            check(ready.await(5, TimeUnit.SECONDS)) { "WebView JavaScript callback timed out" }
            return result.get()
        }
        fun waitFor(script: String) {
            val deadline = System.nanoTime() + 30_000_000_000L
            while (evaluate(script) != "true") {
                check(System.nanoTime() < deadline) { "WebView did not become ready: $script" }; Thread.sleep(100)
            }
        }
        try {
            waitFor("!!document.querySelector('#composer') && document.body.dataset.native === 'true' && document.querySelectorAll('#main-nav button').length === 5")
            check(evaluate("location.href") == "\"https://nodellm.local/\"")
            check(evaluate("document.querySelector('#stop-generation').hidden") == "true")
            val probe = NativeProbe(::evaluate, ::waitFor)
            check(probe.json("/api/session")["role"].asString == "MASTER")
            check(evaluate("typeof window.NodeLLM === 'undefined'") == "true") { "Legacy JavascriptInterface still exposed" }
            check(probe.request("GET", "/api/admin").first == 404)
            val modelDeadline = System.nanoTime() + 120_000_000_000L
            while (node.modelTask.state == "LOADING") { check(System.nanoTime() < modelDeadline) { "Model restore timeout" }; Thread.sleep(100) }
            check(!node.preferences.contains("model-file") || node.backend.models.isNotEmpty()) { "Configured model did not restore: ${node.modelTask.view()}" }
            val configurationBefore = node.preferences.all
            val streaming = if (node.backend.models.isNotEmpty()) probe.stream("Rispondi solo: ciao. /no_think", 12).also {
                check(it["state"].asString == "COMPLETED" && it["streamed"].asString == it["output"].asString && it["deltas"].asInt >= 2) { "Native stream: $it" }
            }.let { mapOf("deltas" to it["deltas"].asInt, "matchesFinalOutput" to true) } else mapOf("skipped" to "No model di produzione caricato")
            val pages = WorkspacePagesSmoke.check(::evaluate, ::waitFor, probe) { name ->
                activity?.let { VisibleActivitySmoke.capture(instrumentation, it, name) } ?: emptyMap()
            }
            check(node.preferences.all == configurationBefore) { "Read-only navigation changed server configuration" }
            val history = HistoryDrawerSmoke.check(::evaluate, ::waitFor, probe)
            val pagedHistory = PagedHistorySmoke.check(::evaluate, ::waitFor, probe)
            val attachmentUi=AttachmentUiSmoke.check(::evaluate,::waitFor,probe)
            val tools = ToolUiSmoke.check(::evaluate, ::waitFor, probe) { name -> activity?.let { VisibleActivitySmoke.capture(instrumentation, it, name) } ?: emptyMap() }
            val rendering = RenderingSmoke.check(::evaluate, ::waitFor)
            val messageTouch = activity?.let { MessageHoldTouchSmoke.check(instrumentation,web,::evaluate,::waitFor,probe) { VisibleActivitySmoke.capture(instrumentation,it,"ui-history") } } ?: mapOf("skipped" to "Offscreen WebView")
            val keyboard = activity?.let { KeyboardSmoke.check(instrumentation, it, ::evaluate) } ?: mapOf("skipped" to "Offscreen WebView")
            val palette = WebThemeSmoke.check(::evaluate, ::waitFor) { name ->
                activity?.let { VisibleActivitySmoke.capture(instrumentation, it, name) } ?: emptyMap()
            }
            val provider = WebView.getCurrentWebViewPackage()?.versionName ?: "unknown"
            instrumentation.runOnMainSync {
                check(errors.isEmpty()) { "WebView JavaScript errors: $errors" }
                check(!web.settings.allowFileAccess && !web.settings.allowContentAccess)
                check(web.settings.mixedContentMode == WebSettings.MIXED_CONTENT_NEVER_ALLOW)
            }
            return mapOf("mode" to if (activity == null) "offscreen" else "visible", "providerVersion" to provider, "assetsLoaded" to true,
                "nativeChannelMaster" to true, "legacyBridgeAbsent" to true, "nativeStreaming" to streaming,
                "navigation" to true, "themeToggle" to true, "javascriptErrors" to 0,
                "palette" to palette, "pages" to pages, "tools" to tools, "history" to history, "pagedHistory" to pagedHistory,"attachments" to attachmentUi,"keyboard" to keyboard,"rendering" to rendering,"messageTouch" to messageTouch,
                "visibleActivityTested" to (activity != null), "keyguardModified" to false)
        } catch (error: Exception) {
            val diagnostics = evaluate("JSON.stringify({origin:location.origin,view:document.body.dataset.view,work:document.body.dataset.workView,title:document.querySelector('#page-title')?.textContent,composer:!!document.querySelector('#composer'),account:document.querySelector('#account-name')?.textContent,toast:document.querySelector('#toast')?.textContent})")
            throw IllegalStateException("${error.message}; UI=$diagnostics; JS=$errors", error)
        } finally {
            instrumentation.runOnMainSync {
                web.webChromeClient = previousChrome
                if (activity == null) { channel?.close(); web.destroy() }
            }
        }
    }
}
