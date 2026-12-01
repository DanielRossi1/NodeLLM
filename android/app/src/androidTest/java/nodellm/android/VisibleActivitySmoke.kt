package nodellm.android

import android.app.Instrumentation
import android.app.KeyguardManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.view.WindowInsetsController
import android.view.PixelCopy
import android.os.Handler
import android.os.Looper
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.io.File

object VisibleActivitySmoke {
    fun start(instrumentation: Instrumentation): MainActivity {
        val context = instrumentation.targetContext
        check(!context.getSystemService(KeyguardManager::class.java).isKeyguardLocked) {
            "Unlock the phone manually before running --ui"
        }
        // startActivitySync has an unbounded idle wait; use a bounded lifecycle monitor.
        val monitor = instrumentation.addMonitor(MainActivity::class.java.name, null, false)
        try {
            context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            val activity = monitor.waitForActivityWithTimeout(15_000) as? MainActivity
                ?: error("NodeLLM activity did not start within 15 seconds")
            instrumentation.runOnMainSync {
                check(activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON != 0) {
                    "NodeLLM does not keep its visible screen awake"
                }
            }
            return activity
        } finally { instrumentation.removeMonitor(monitor) }
    }

    fun capture(instrumentation: Instrumentation, activity: MainActivity, name: String = "ui"): Map<String, Any> {
        require(name in setOf("ui", "ui-light", "ui-dark", "ui-models", "ui-profile", "ui-node", "ui-settings", "ui-server", "ui-server-priority", "ui-tools", "ui-code", "ui-queue", "ui-clients", "ui-history"))
        val layout = mutableMapOf<String, Any>()
        instrumentation.runOnMainSync {
            check(activity.hasWindowFocus()) { "NodeLLM is not the focused activity" }
            if (Build.VERSION.SDK_INT >= 30) {
                val decor = activity.window.decorView
                val insets = decor.rootWindowInsets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                val container = activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as ViewGroup
                val background = (container.background as ColorDrawable).color
                val mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                    WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
                val actual = activity.window.insetsController!!.systemBarsAppearance and mask
                check(actual == if (Color.luminance(background) > 0.5f) mask else 0) {
                    "System bar icons do not contrast with the app background"
                }
                layout["systemBarAppearanceMatches"] = true
                layout["systemBarBackground"] = String.format("#%06x", background and 0xffffff)
                val bounds = Rect().also { check(container.getChildAt(0).getGlobalVisibleRect(it)) }
                check(bounds.top >= insets.top && bounds.bottom <= decor.height - insets.bottom) {
                    "WebView overlaps system bars: $bounds, $insets"
                }
                check(bounds.left >= insets.left && bounds.right <= decor.width - insets.right)
                layout["systemBarsExcluded"] = true
                layout["contentBounds"] = bounds.toShortString()
                layout["systemInsets"] = insets.toString()
            }
        }
        lateinit var image: Bitmap
        val ready = CountDownLatch(1)
        var result = -1
        instrumentation.runOnMainSync {
            val web = (activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as ViewGroup).getChildAt(0)
            val location = IntArray(2).also { web.getLocationInWindow(it) }
            val source = Rect(location[0], location[1], location[0] + web.width, location[1] + web.height)
            image = Bitmap.createBitmap(web.width, web.height, Bitmap.Config.ARGB_8888)
            PixelCopy.request(activity.window, source, image, { code -> result = code; ready.countDown() }, Handler(Looper.getMainLooper()))
        }
        if (!ready.await(5, TimeUnit.SECONDS) || result != PixelCopy.SUCCESS) {
            image.recycle(); error("Could not copy NodeLLM window: $result")
        }
        try {
            val directory = File(instrumentation.targetContext.filesDir, "smoke").apply { mkdirs() }
            File(directory, "$name.png.partial").also { partial ->
                partial.outputStream().use { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                check(partial.renameTo(File(directory, "$name.png")))
            }
            return mapOf("focused" to true, "nativeMaster" to true, "keepScreenOn" to true, "layout" to layout,
                "appWindowOnly" to true, "screenshot" to "smoke/$name.png", "width" to image.width, "height" to image.height)
        } finally { image.recycle() }
    }
}
