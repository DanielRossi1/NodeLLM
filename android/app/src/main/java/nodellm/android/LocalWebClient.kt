package nodellm.android

import android.content.Context
import android.util.Log
import android.webkit.*
import nodellm.gateway.WebAssets
import nodellm.core.ExternalLinks

class LocalWebClient(private val context: Context, private val loaded: (WebView) -> Unit = {},
                     /** Answers a dead renderer: true when the owner replaced the WebView, so the app keeps running. */
                     private val rendererGone: (WebView, RenderProcessGoneDetail) -> Boolean = { _, _ -> false }) : WebViewClient() {
    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean = rendererGone(view, detail)
    /** The WebView never leaves the local UI. A link the user taps (sources, citations) opens in the system browser;
     *  navigations without a gesture, subframes and other schemes stay blocked, as before. */
    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
        if (local(request.url)) return false
        if (request.isForMainFrame && request.hasGesture() && ExternalLinks.allowed(request.url.scheme, request.url.host, request.url.userInfo))
            runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, request.url)
                .addCategory(android.content.Intent.CATEGORY_BROWSABLE).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
        return true
    }
    override fun onPageFinished(view: WebView, url: String) {
        if (local(android.net.Uri.parse(url))) loaded(view)
    }
    override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, errorResponse: WebResourceResponse) {
        if (local(request.url) && errorResponse.statusCode >= 400)
            Log.w(WebConsoleLog.TAG, WebConsoleLog.httpErrorLine(request.url.path.orEmpty(), errorResponse.statusCode))
    }
    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
        val file = if (local(request.url) && request.method == "GET") WebAssets.files[request.url.path] else null
        if (file == null) {
            if (local(request.url)) Log.w(WebConsoleLog.TAG, WebConsoleLog.missingAssetLine(request.url.path.orEmpty()))
            return WebResourceResponse("text/plain", "UTF-8", 404, "Not Found", emptyMap(), byteArrayOf().inputStream())
        }
        return WebResourceResponse(WebAssets.type(file), "UTF-8", 200, "OK", WebAssets.headersFor(request.url.path ?: ""), context.assets.open(file))
    }
    private fun local(url: android.net.Uri) = url.scheme == "https" && url.host == "nodellm.local" && url.port == -1
}
