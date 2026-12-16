package nodellm.android

import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.webkit.WebMessage
import android.webkit.WebMessagePort
import android.webkit.WebView
import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import nodellm.gateway.ExportFiles
import nodellm.gateway.JsonDepth
import nodellm.gateway.RequestBodyLimits
import nodellm.gateway.awaitUpdate
import nodellm.gateway.Reply
import nodellm.core.ChannelWork
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Asynchronous master channel. A WebMessagePort is posted only to the https://nodellm.local
 * origin after each page load; there is no JavascriptInterface and no bearer secret.
 * Requests run off the UI thread; job watches push token deltas until the job ends.
 */
class NativeChannel(private val node: NodeRuntime, private var web: WebView,
                    private val backup: (String,(Reply)->Unit)->Unit = { _,done -> done(Reply.error(503,"SAVE_UNAVAILABLE","Document saving is unavailable.")) },
                    private val appearance: (String) -> Unit = {},
                    private val exporter: (ExportFiles.Export,(Reply)->Unit)->Unit = { _,done -> done(Reply.error(503,"EXPORT_UNAVAILABLE","Saving and sharing are unavailable.")) },
                    /** Whether a camera app can take a photo; asked by the page before it shows its camera button. */
                    private val cameraAvailable: () -> Boolean = { false }) {
    private val main = Handler(Looper.getMainLooper())
    private val gson = GsonBuilder().serializeNulls().create()
    private val requests = ChannelWork(Executors.newFixedThreadPool(4) { Thread(it, "nodellm-native-request").apply { isDaemon = true } })
    /** Status reads get their own lane, so long admin work (reload, download, tuning) cannot starve /api/status. */
    private val probes = ChannelWork(Executors.newFixedThreadPool(2) { Thread(it, "nodellm-native-probe").apply { isDaemon = true } })
    private val streams = ChannelWork(Executors.newFixedThreadPool(MAXIMUM_STREAMS) { Thread(it, "nodellm-native-stream").apply { isDaemon = true } })
    private val openStreams = AtomicInteger()
    @Volatile private var port: WebMessagePort? = null
    private val epoch = BridgeEpoch()
    @Volatile private var closed = false

    /** UI thread, after every load of the local origin: replaces the previous page's port. */
    fun attach() {
        if (closed) return
        port?.close()
        val current = epoch.advance()
        val (local, remote) = web.createWebMessageChannel()
        local.setWebMessageCallback(object : WebMessagePort.WebMessageCallback() {
            override fun onMessage(source: WebMessagePort, message: WebMessage) { receive(current, message.data) }
        }, main)
        port = local
        web.postWebMessage(WebMessage(HANDSHAKE, arrayOf(remote)), Uri.parse(ORIGIN))
    }

    /**
     * UI thread: the WebView was replaced after its renderer died. Replies still in flight for the dead page are dropped
     * at once, so the replacement never waits on them; the next load of the page attaches the channel to it.
     */
    fun rebind(replacement: WebView) {
        web = replacement; epoch.advance()
        port?.close(); port = null
    }

    fun event(name: String) = send(epoch.current(), mapOf("kind" to "event", "name" to name))

    fun close() {
        closed = true; epoch.advance()
        main.post { port?.close(); port = null }
        requests.close(); probes.close(); streams.close()
    }

    private fun receive(current: Int, data: String?) {
        if (closed || !epoch.isCurrent(current)) return
        val message = runCatching { JsonDepth.enforce((data ?: "").toByteArray(Charsets.UTF_8)); JsonParser.parseString(data ?: "").asJsonObject }.getOrNull() ?: return
        val id = runCatching { message.get("id").asLong }.getOrNull() ?: return
        when (runCatching { message.get("kind").asString }.getOrNull()) {
            "history-export" -> runCatching { message.get("transfer").asString }.getOrNull()?.let { transfer ->
                backup(transfer) { reply -> send(current,mapOf("kind" to "reply","id" to id,"status" to reply.status,"body" to reply.body)) }
            }
            // A file made in the page (chart PNG, HTML block): validated off the UI thread, then the picker or share sheet.
            "file-export" -> requests.submit({ !closed && epoch.isCurrent(current) }) {
                val answer = { reply: Reply -> send(current, mapOf("kind" to "reply", "id" to id, "status" to reply.status, "body" to reply.body)) }
                try { val file = ExportFiles.parse(message); main.post { if (!closed && epoch.isCurrent(current)) exporter(file, answer) } }
                catch (error: IllegalArgumentException) { answer(Reply.error(400, "INVALID_EXPORT", error.message ?: "Invalid file.")) }
            }
            "camera-available" -> send(current, mapOf("kind" to "reply", "id" to id, "status" to 200, "body" to """{"available":${runCatching(cameraAvailable).getOrDefault(false)}}"""))
            "request" -> (if (isStatusRead(message)) probes else requests).submit({ !closed && epoch.isCurrent(current) }) { reply(current, id, message) }
            "watch" -> watch(current, id, runCatching { message.get("job").asString }.getOrDefault(""))
            "appearance" -> runCatching { message.get("color").asString }.getOrNull()?.let(appearance)
        }
    }

    private fun reply(current: Int, id: Long, message: JsonObject) {
        val reply = try {
            val method = message.get("method").asString; val path = message.get("path").asString
            val body = message.get("body")?.takeIf { !it.isJsonNull }?.asString ?: ""
            // Same per-route byte limit as the HTTP adapters, measured on the UTF-8 bytes actually dispatched.
            val bodyBytes = body.toByteArray()
            if (bodyBytes.size > RequestBodyLimits.maximumBytes(method, path, "application/json")) Reply.error(413, "BODY_TOO_LARGE", "Request is too large.")
            else node.gateway.nativeDispatch(node.master, method, path, "application/json", bodyBytes)
        } catch (_: Exception) { Reply.error(400, "INVALID_NATIVE_REQUEST", "Invalid app request.") }
        catch (error: Throwable) {
            // Every request gets an answer: an Error inside the node must not leave the page waiting for its timeout.
            android.util.Log.e("NodeLLM", "Native request failed: ${error.javaClass.name}")
            Reply.error(500, "STATUS_UNAVAILABLE", "The node could not answer. Try again.")
        }
        send(current, mapOf("kind" to "reply", "id" to id, "status" to reply.status, "body" to reply.body))
    }

    private fun isStatusRead(message: JsonObject) = runCatching {
        message.get("method").asString == "GET" && message.get("path").asString.startsWith("/api/status")
    }.getOrDefault(false)

    private fun watch(current: Int, id: Long, job: String) {
        if (openStreams.incrementAndGet() > MAXIMUM_STREAMS) {
            openStreams.decrementAndGet()
            send(current, end(id, null, "Too many active updates: try again shortly.")); return
        }
        node.gateway.observed(node.master, job)
        val accepted = streams.submit({ !closed && epoch.isCurrent(current) }, discarded = { openStreams.decrementAndGet() }) {
            try {
                var offset = 0; var state: Any? = null
                while (epoch.isCurrent(current)) {
                    val update = node.engine.awaitUpdate(node.master, job, offset, 1000)
                        ?: run { send(current, end(id, null, "Request unavailable.")); return@submit }
                    if (update.text.isNotEmpty() || update.state != state)
                        send(current, mapOf("kind" to "delta", "id" to id, "state" to update.state, "text" to update.text))
                    offset = update.nextOffset; state = update.state
                    if (update.terminal) { send(current, end(id, update.state, update.error)); return@submit }
                }
            } catch (_: Exception) { send(current, end(id, null, "Update interrupted.")) }
            finally { openStreams.decrementAndGet() }
        }
        if (!accepted) openStreams.decrementAndGet()
    }

    private fun end(id: Long, state: Any?, error: String?) = mapOf("kind" to "end", "id" to id, "state" to state, "error" to error)

    private fun send(current: Int, value: Map<String, Any?>) {
        val text = gson.toJson(value)
        main.post { if (!closed && epoch.isCurrent(current)) runCatching { port?.postMessage(WebMessage(text)) } }
    }

    companion object {
        const val ORIGIN = "https://nodellm.local"
        const val HANDSHAKE = "nodellm:port"
        private const val MAXIMUM_STREAMS = 3
    }
}
