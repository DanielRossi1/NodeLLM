package nodellm.android

import android.app.Instrumentation
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.webkit.WebView
import com.google.gson.Gson
import com.google.gson.JsonParser

/** Real touchscreen events into the visible app, using its discovered WebView bounds. */
object MessageHoldTouchSmoke {
    fun check(instrumentation: Instrumentation,web: WebView,evaluate: (String)->String,waitFor: (String)->Unit,
              probe: NativeProbe,capture: ()->Map<String,Any>): Map<String,Any> {
        val profile=probe.json("/api/profile");var id: String?=null
        fun close() { evaluate("document.querySelector('#message-menu').dispatchEvent(new KeyboardEvent('keydown',{key:'Escape',bubbles:true}))") }
        try {
            probe.request("PATCH","/api/profile","""{"historyEnabled":true}""")
            val header=probe.request("POST","/api/chats/archive","""{"title":"Fixture touch messaggi"}""").second
            id=header["id"].asString
            val rows="""[{"type":"user","text":"Prova pressione lunga"},{"type":"assistant","complete":true,"text":${Gson().toJson("Risposta fixture.\n\n".repeat(100))}}]"""
            check(probe.request("POST","/api/chats/$id/messages","""{"expectedVersion":${header["version"]},"messages":$rows}""").first==200)
            evaluate("window.__touchReady=false;import('https://nodellm.local/chat.js').then(async c=>{await c.reset();await c.open('$id');window.__touchReady=true;})")
            // Opening a chat follows it to the end on the next frame; scroll back up on every poll until the
            // virtualized timeline mounts the first (user) message at the top.
            waitFor("(()=>{const s=document.querySelector('#chat-scroll');if(window.__touchReady)s.scrollTop=0;return window.__touchReady && !!document.querySelector('.message.user') && s.scrollTop<2;})()")
            Thread.sleep(300)
            val point=JsonParser.parseString(evaluate("(()=>{const r=document.querySelector('.message.user').getBoundingClientRect();return {x:r.left+r.width/2,y:r.top+Math.min(20,r.height/2),width:innerWidth};})()")).asJsonObject
            var origin=IntArray(2);var scale=1f
            instrumentation.runOnMainSync { web.getLocationOnScreen(origin);scale=web.width/point["width"].asFloat }
            val x=origin[0]+point["x"].asFloat*scale;val y=origin[1]+point["y"].asFloat*scale
            fun inject(action: Int,down: Long,atY: Float=y) {
                val event=MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,x,atY,0)
                try { event.source=InputDevice.SOURCE_TOUCHSCREEN;check(instrumentation.uiAutomation.injectInputEvent(event,true)) }
                finally { event.recycle() }
            }
            var down=SystemClock.uptimeMillis();inject(MotionEvent.ACTION_DOWN,down);Thread.sleep(80);inject(MotionEvent.ACTION_UP,down)
            Thread.sleep(700);check(evaluate("document.querySelector('#message-menu').open")=="false") { "Simple tap opened message menu" }
            down=SystemClock.uptimeMillis();inject(MotionEvent.ACTION_DOWN,down);Thread.sleep(750)
            waitFor("document.querySelector('#message-menu').open")
            inject(MotionEvent.ACTION_UP,down);Thread.sleep(150)
            check(evaluate("Array.from(document.querySelectorAll('#message-menu button')).map(b=>b.textContent).join(',')")=="\"Copy,Edit and resend,Delete\"")
            check(evaluate("!document.querySelector('.message-options')")=="true")
            val image=capture();close()
            down=SystemClock.uptimeMillis();inject(MotionEvent.ACTION_DOWN,down)
            for(step in 1..12){Thread.sleep(15);inject(MotionEvent.ACTION_MOVE,down,y-step*8*scale)}
            inject(MotionEvent.ACTION_UP,down,y-96*scale);Thread.sleep(800)
            check(evaluate("!document.querySelector('#message-menu').open && document.querySelector('#chat-scroll').scrollTop>0")=="true") { "Scroll opened menu or did not scroll" }
            return mapOf("realTouchEvents" to true,"shortTapInert" to true,"longPressMenu" to true,"scrollCancels" to true,"noDots" to true,"capture" to image)
        } finally {
            close();evaluate("import('https://nodellm.local/chat.js').then(c=>c.reset());delete window.__touchReady")
            if(id!=null)probe.request("DELETE","/api/chats/$id/family")
            check(probe.request("PATCH","/api/profile",profile.toString()).first==200)
        }
    }
}
