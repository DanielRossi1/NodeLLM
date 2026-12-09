package nodellm.android

import android.content.*
import android.os.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import nodellm.gateway.*
import org.json.JSONObject

/**
 * Client of [BrowserService]. Blocking calls for the tool worker thread (never the main thread). Cancellation sends an abort
 * and returns as soon as the service answers; a lost process fails the call with an actionable message.
 * [fixturePort] is honored by debuggable builds only (instrumentation tests).
 */
class AndroidBrowserEngine(private val context: Context, private val fixturePort: Int = 0) : BrowserEngine {
    private class Call { val latch = CountDownLatch(1); @Volatile var data: Bundle? = null }
    private val calls = ConcurrentHashMap<Int, Call>(); private val sequence = AtomicInteger(1)
    private val replies = Messenger(Handler(Looper.getMainLooper()) { m -> calls[m.what]?.let { it.data = m.data; it.latch.countDown() }; true })
    @Volatile private var service: Messenger? = null; @Volatile private var lost = false
    private var connection: ServiceConnection? = null

    private fun connect() {
        if (service != null) return
        check(!lost) { "The browser process ended. Call browser.close, then browser.open again." }
        val ready = CountDownLatch(1)
        val link = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) { service = Messenger(binder); ready.countDown() }
            override fun onServiceDisconnected(name: ComponentName) { service = null; lost = true; calls.values.forEach { it.latch.countDown() } }
            override fun onBindingDied(name: ComponentName) = onServiceDisconnected(name)
        }
        connection = link
        if (!context.bindService(Intent(context, BrowserService::class.java).putExtra(BrowserService.EXTRA_FIXTURE_PORT, fixturePort), link, Context.BIND_AUTO_CREATE))
            throw BrowserFailure("The browser could not start on this device.")
        if (!ready.await(10, TimeUnit.SECONDS)) throw BrowserFailure("The browser did not start in time.")
    }

    private fun call(command: String, cancelled: () -> Boolean, limitMillis: Long = 45_000, fill: Bundle.() -> Unit = {}): Bundle {
        connect()
        val id = sequence.getAndIncrement(); val call = Call().also { calls[id] = it }
        try {
            service!!.send(Message.obtain().apply { what = id; replyTo = replies; data = Bundle().apply { putString("cmd", command); fill() } })
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(limitMillis); var abortedAt = 0L
            while (!call.latch.await(50, TimeUnit.MILLISECONDS)) {
                if (lost) throw BrowserFailure("The browser process ended. Call browser.close, then browser.open again.")
                if (abortedAt == 0L && (cancelled() || System.nanoTime() > deadline)) {
                    abortedAt = System.nanoTime(); runCatching { service?.send(Message.obtain().apply { what = 0; data = Bundle().apply { putString("cmd", "abort") } }) }
                }
                if (abortedAt != 0L && System.nanoTime() > abortedAt + 5_000_000_000L) throw BrowserFailure("Browser action cancelled.")
            }
            val data = call.data ?: throw BrowserFailure("The browser process ended. Call browser.close, then browser.open again.")
            data.getString("error")?.let { throw BrowserFailure(it) }
            return data
        } finally { calls.remove(id) }
    }

    private fun snapshot(data: Bundle): BrowserSnapshot {
        val page = JSONObject(data.getString("json") ?: error("Empty page"))
        val rows = page.getJSONArray("e")
        val entries = (0 until minOf(rows.length(), 6000)).map { rows.getJSONArray(it).let { row ->
            BrowserEntry(if (row.getString(0) == "t") "text" else row.getString(0), row.getInt(1), row.getString(2)) } }
        return BrowserSnapshot(page.optString("url"), page.optString("title"), entries, data.getString("thumb"))
    }

    override fun open(url: String, cancelled: () -> Boolean) = snapshot(call("open", cancelled, 40_000) { putString("url", url) })
    override fun read(cancelled: () -> Boolean) = snapshot(call("read", cancelled))
    override fun click(id: Int, cancelled: () -> Boolean) = snapshot(call("click", cancelled) { putInt("id", id) })
    override fun type(id: Int, text: String, submit: Boolean, cancelled: () -> Boolean) =
        snapshot(call("type", cancelled) { putInt("id", id); putString("text", text); putBoolean("submit", submit) })
    override fun back(cancelled: () -> Boolean) = snapshot(call("back", cancelled))

    /** Wipes the session profile in the service, then unbinds, which ends the :browser process. */
    override fun close() {
        if (service != null && !lost) runCatching { call("close", { false }, 8_000) }
        connection?.let { runCatching { context.unbindService(it) } }; connection = null; service = null
    }
}
