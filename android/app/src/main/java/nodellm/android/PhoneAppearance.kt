package nodellm.android

import android.graphics.Color
import android.os.Build
import android.view.View
import android.view.Window
import android.view.WindowInsetsController
import android.webkit.WebView

/** Color only: theme updates cannot change keyguard, permissions or master access. */
object PhoneAppearance {
    @Suppress("DEPRECATION") // System bar colors/legacy flags are needed on supported API 26–29.
    fun apply(window: Window, web: WebView, hex: String) {
        if (!hex.matches(Regex("#[0-9a-fA-F]{6}"))) return
        val background = Color.parseColor(hex)
        (web.parent as? View)?.setBackgroundColor(background)
        val light = Color.luminance(background) > 0.5f
        window.statusBarColor = background
        window.navigationBarColor = background
        if (Build.VERSION.SDK_INT >= 30) {
            val mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            window.insetsController?.setSystemBarsAppearance(if (light) mask else 0, mask)
        } else {
            val mask = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
            window.decorView.systemUiVisibility = (window.decorView.systemUiVisibility and mask.inv()) or
                if (light) mask else 0
        }
    }
}
