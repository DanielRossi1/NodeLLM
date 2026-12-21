package nodellm.android

import android.content.Context
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.util.Log
import android.webkit.ConsoleMessage
import android.webkit.ValueCallback
import android.webkit.WebView
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebSettings
import android.webkit.JsResult
import android.webkit.WebChromeClient

/** Opens the system picker for an `<input type=file>`; must always answer the callback, even with null. */
internal typealias FileChooser = (ValueCallback<Array<Uri>>, WebChromeClient.FileChooserParams) -> Boolean

/** Shared production WebView setup; callers own its lifecycle and attach the native channel on load. */
object LocalWebSurface {
    fun create(context: Context, chooser: FileChooser? = null, loaded: (WebView) -> Unit,
               rendererGone: (WebView, RenderProcessGoneDetail) -> Boolean = { _, _ -> false }): WebView {
        // Chrome DevTools can drive the master page; only debuggable builds may expose it. Release builds stay closed.
        WebView.setWebContentsDebuggingEnabled((context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0)
        return WebView(context).apply { configure(context, chooser, loaded, rendererGone) }
    }

    private fun WebView.configure(context: Context, chooser: FileChooser?, loaded: (WebView) -> Unit, rendererGone: (WebView, RenderProcessGoneDetail) -> Boolean) {
        // Important while the app is shown; waived when hidden, so the renderer does not keep memory the node needs for inference.
        // A renderer that still dies is replaced by the owner.
        setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, true)
        settings.apply {
            javaScriptEnabled = true; domStorageEnabled = true
            allowFileAccess = false; allowContentAccess = false
            setSupportMultipleWindows(false); mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        }
        webViewClient = LocalWebClient(context, loaded, rendererGone)
        // window.confirm and window.alert are answered by native dialogs; attachment pickers use the chooser.
        webChromeClient = object : WebChromeClient() {
            override fun onJsConfirm(view: WebView, url: String, message: String, result: JsResult) = PageDialogs.confirm(view, message, result)
            override fun onJsAlert(view: WebView, url: String, message: String, result: JsResult) = PageDialogs.alert(view, message, result)
            override fun onShowFileChooser(view: WebView, callback: ValueCallback<Array<Uri>>, params: FileChooserParams) =
                chooser?.invoke(callback, params) ?: false
            override fun onConsoleMessage(message: ConsoleMessage): Boolean {
                WebConsoleLog.consoleLine(message.messageLevel().name, message.sourceId().orEmpty(), message.lineNumber(), message.message().orEmpty())
                    ?.let { Log.w(WebConsoleLog.TAG, it) }
                return false
            }
        }
    }
}
