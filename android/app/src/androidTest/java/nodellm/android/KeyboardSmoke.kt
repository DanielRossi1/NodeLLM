package nodellm.android

import android.app.Instrumentation
import android.view.MotionEvent
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.inputmethod.InputMethodManager
import android.webkit.WebView

object KeyboardSmoke {
    fun check(instrumentation: Instrumentation, activity: MainActivity, evaluate: (String) -> String): Map<String, Any> {
        lateinit var web: WebView
        val input = activity.getSystemService(InputMethodManager::class.java)
        val point = com.google.gson.JsonParser.parseString(com.google.gson.JsonParser.parseString(evaluate(
            "JSON.stringify((()=>{const b=document.querySelector('#prompt').getBoundingClientRect();return {x:b.left+b.width/2,y:b.top+b.height/2,width:innerWidth};})())"
        )).asString).asJsonObject
        instrumentation.runOnMainSync {
            web = (activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as ViewGroup).getChildAt(0) as WebView
            val scale = web.width / point["width"].asFloat
            val time = android.os.SystemClock.uptimeMillis()
            web.requestFocus()
            for (action in listOf(MotionEvent.ACTION_DOWN,MotionEvent.ACTION_UP)) {
                MotionEvent.obtain(time,time,action,point["x"].asFloat*scale,point["y"].asFloat*scale,0).also { event -> web.dispatchTouchEvent(event); event.recycle() }
            }
            input.showSoftInput(web,InputMethodManager.SHOW_IMPLICIT)
        }
        fun visible(): Boolean { var shown = false; instrumentation.runOnMainSync { shown = activity.window.decorView.rootWindowInsets.isVisible(WindowInsets.Type.ime()) }; return shown }
        try {
            val deadline = System.nanoTime() + 5_000_000_000L
            while (!visible() && System.nanoTime() < deadline) Thread.sleep(100)
            if (!visible()) return mapOf("skipped" to "La tastiera software non è stata mostrata dal sistema")
            Thread.sleep(500)
            check(evaluate("document.querySelector('#composer').getBoundingClientRect().bottom <= innerHeight + 1") == "true") { "Composer is covered when IME is visible" }
            check(evaluate("document.querySelector('#prompt') === document.activeElement") == "true")
            return mapOf("realImeVisible" to true,"composerAboveKeyboard" to true,"inputFocused" to true)
        } finally {
            evaluate("document.querySelector('#prompt').blur()")
            instrumentation.runOnMainSync { input.hideSoftInputFromWindow(web.windowToken,0) }
            val deadline = System.nanoTime() + 5_000_000_000L
            while (visible() && System.nanoTime() < deadline) Thread.sleep(100)
        }
    }
}
