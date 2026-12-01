package nodellm.android

import android.app.Activity
import android.app.AlertDialog
import android.webkit.JsResult
import android.webkit.WebView

/**
 * Native answers for the page's window.confirm and window.alert. WebView's default answers confirm with false
 * without showing anything, so every confirmation on the phone silently failed. The page waits for the answer
 * while the dialog is open, and a dismissed dialog cancels, so each JsResult is answered exactly once.
 */
object PageDialogs {
    fun confirm(view: WebView, message: String, result: JsResult): Boolean = show(view, message, result, withCancel = true)

    fun alert(view: WebView, message: String, result: JsResult): Boolean = show(view, message, result, withCancel = false)

    private fun show(view: WebView, message: String, result: JsResult, withCancel: Boolean): Boolean {
        val activity = view.context as? Activity
        if (activity == null || activity.isFinishing) { result.cancel(); return true }
        val builder = AlertDialog.Builder(activity).setMessage(message)
            .setPositiveButton(R.string.dialog_ok) { _, _ -> result.confirm() }
            .setOnCancelListener { result.cancel() }
        if (withCancel) builder.setNegativeButton(R.string.dialog_cancel) { _, _ -> result.cancel() }
        builder.show()
        return true
    }
}
