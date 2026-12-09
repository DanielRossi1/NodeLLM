package nodellm.android

import android.app.Service
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.*
import android.webkit.WebView
import java.io.File

/**
 * The :browser process: an offscreen WebView with its own data directory, separate from the app UI WebView.
 * Created on bind; a session's data is wiped when the process starts, when the client closes it and after [IDLE_MILLIS] idle.
 * Only the node process binds it (not exported); the process ends with its last client, like the sandbox.
 */
class BrowserService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private var driver: BrowserDriver? = null
    private val idle = Runnable { stopProcess() }
    private val messenger = Messenger(Handler(Looper.getMainLooper()) { message -> handle(message); true })

    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= 28) WebView.setDataDirectorySuffix(SUFFIX)
        wipeFiles()
    }

    override fun onBind(intent: Intent): IBinder {
        val debuggable = (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        val port = if (debuggable) intent.getIntExtra(EXTRA_FIXTURE_PORT, 0) else 0
        val public = PublicBrowserFetcher()
        if (driver == null) driver = BrowserDriver(applicationContext, if (port > 0) FixtureFetcher(port, public) else public)
        return messenger.binder
    }

    private fun handle(message: Message) {
        val driver = driver ?: return
        val data = message.data; val reply = message.replyTo; val seq = message.what
        main.removeCallbacks(idle); main.postDelayed(idle, IDLE_MILLIS)
        val send: (BrowserResult) -> Unit = { result ->
            runCatching { reply.send(Message.obtain().apply { what = seq; this.data = Bundle().apply {
                putString("json", result.json); putString("thumb", result.thumbnail); putString("error", result.error) } }) }
        }
        when (data.getString("cmd")) {
            "open" -> driver.open(data.getString("url").orEmpty(), send)
            "read" -> driver.read(send)
            "back" -> driver.back(send)
            "click" -> driver.click(data.getInt("id"), send)
            "type" -> driver.type(data.getInt("id"), data.getString("text").orEmpty(), data.getBoolean("submit"), send)
            "abort" -> driver.abort()
            "close" -> { driver.destroy(); this.driver = null; wipeFiles(); send(BrowserResult("{}", null, null)) }
        }
    }

    private fun wipeFiles() {
        File(applicationInfo.dataDir, "app_webview_$SUFFIX").deleteRecursively()
        File(cacheDir, "WebView").listFiles()?.filter { it.name.contains(SUFFIX) }?.forEach { it.deleteRecursively() }
    }
    private fun stopProcess() { runCatching { driver?.destroy() }; wipeFiles(); Process.killProcess(Process.myPid()) }
    override fun onDestroy() { main.removeCallbacks(idle); stopProcess(); super.onDestroy() }

    companion object {
        const val SUFFIX = "browser"
        const val EXTRA_FIXTURE_PORT = "fixturePort"
        private const val IDLE_MILLIS = 300_000L
    }
}
