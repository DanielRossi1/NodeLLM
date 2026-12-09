package nodellm.android

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.util.Base64
import android.webkit.*
import java.io.ByteArrayOutputStream

/**
 * The offscreen WebView of the :browser process. Locked down: no bridge, no file or content access, no popups, downloads,
 * file choosers, dialogs or device permissions, and no network load except the responses [BrowserIntercept] serves.
 */
object BrowserWebView {
    const val WIDTH = 480
    const val HEIGHT = 800

    fun create(context: Context, intercept: BrowserIntercept, onState: (loading: Boolean) -> Unit, onDead: () -> Unit): WebView {
        val web = WebView(context)
        web.settings.apply {
            javaScriptEnabled = true; domStorageEnabled = true; allowFileAccess = false; allowContentAccess = false
            javaScriptCanOpenWindowsAutomatically = false; setSupportMultipleWindows(false); setGeolocationEnabled(false)
            mediaPlaybackRequiresUserGesture = true; mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            // Only intercepted responses render; measured on device: this does NOT stop worker WebSockets, so BrowserPageScript.HARDEN (injected into every HTML response) removes Worker.
            blockNetworkLoads = true; userAgentString = "Mozilla/5.0 (Linux; Android) NodeLLM-Browser"
        }
        CookieManager.getInstance().apply { setAcceptCookie(true); setAcceptThirdPartyCookies(web, false) }
        web.setDownloadListener { _, _, _, _, _ -> }
        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest) = intercept.serve(request)
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = request.url.scheme != "https"
            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) = onState(true)
            override fun onPageFinished(view: WebView, url: String?) = onState(false)
            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean { onDead(); return true }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onCreateWindow(view: WebView, dialog: Boolean, user: Boolean, message: android.os.Message?) = false
            override fun onJsAlert(view: WebView, url: String, message: String, result: JsResult): Boolean { result.cancel(); return true }
            override fun onJsConfirm(view: WebView, url: String, message: String, result: JsResult): Boolean { result.cancel(); return true }
            override fun onJsPrompt(view: WebView, url: String, message: String, default: String?, result: JsPromptResult): Boolean { result.cancel(); return true }
            override fun onJsBeforeUnload(view: WebView, url: String, message: String, result: JsResult): Boolean { result.cancel(); return true }
            override fun onShowFileChooser(view: WebView, callback: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean { callback.onReceiveValue(null); return true }
            override fun onGeolocationPermissionsShowPrompt(origin: String, callback: GeolocationPermissions.Callback) = callback.invoke(origin, false, false)
            override fun onPermissionRequest(request: PermissionRequest) = request.deny()
        }
        web.measure(android.view.View.MeasureSpec.makeMeasureSpec(WIDTH, android.view.View.MeasureSpec.EXACTLY), android.view.View.MeasureSpec.makeMeasureSpec(HEIGHT, android.view.View.MeasureSpec.EXACTLY))
        web.layout(0, 0, WIDTH, HEIGHT); web.onResume()
        return web
    }

    /** A small JPEG preview (data URL) of the top of the page, for the user's card only; null when nothing was drawn. */
    fun thumbnail(web: WebView): String? = runCatching {
        val bitmap = Bitmap.createBitmap(WIDTH / 2, 150, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).apply { scale(0.5f, 0.5f); web.draw(this) }
        val first = bitmap.getPixel(0, 0)
        if ((0 until bitmap.width step 8).all { x -> (0 until bitmap.height step 8).all { y -> bitmap.getPixel(x, y) == first } }) return null
        val out = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 55, it) }
        "data:image/jpeg;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }.getOrNull()?.takeIf { it.length <= 20_000 }
}
