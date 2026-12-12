package nodellm.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import com.google.gson.JsonParser
import nodellm.gateway.JsonDepth
import nodellm.gateway.NodeEvent
import nodellm.gateway.NodeEventWatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Phone notifications for the master: a response is ready or failed, a tool or question waits for the user, a model or
 * download finished. Polls the master's own state through the native API every two seconds and posts only while the
 * app is not in front (the chat already shows everything). Each kind has its own channel, so Android settings can
 * silence it; on the lock screen only the title is shown.
 */
class EventNotifier(private val context: Context, private val node: NodeRuntime) : AutoCloseable {
    private val watch = NodeEventWatch(node.master.userId)
    private val timer = Executors.newSingleThreadScheduledExecutor(BackgroundThreads.factory("nodellm-notifications"))
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val ids = mutableMapOf<String, Int>()
    private var runs: List<Map<String, Any?>> = emptyList()
    private var runsMoving = true

    fun start() {
        listOf(NodeEventWatch.RESPONSES to ("Responses" to NotificationManager.IMPORTANCE_DEFAULT),
            NodeEventWatch.ACTIONS to ("Approvals and questions" to NotificationManager.IMPORTANCE_HIGH),
            NodeEventWatch.MODELS to ("Models and downloads" to NotificationManager.IMPORTANCE_DEFAULT)).forEach { (id, value) ->
            manager.createNotificationChannel(NotificationChannel(id, value.first, value.second))
        }
        timer.scheduleWithFixedDelay({ runCatching { poll() }.onFailure { android.util.Log.w("NodeLLM", "Notification poll failed", it) } }, 2, 2, TimeUnit.SECONDS)
    }

    private fun get(path: String): com.google.gson.JsonObject? = runCatching {
        val reply = node.gateway.nativeDispatch(node.master, "GET", path, "application/json", ByteArray(0))
        if (reply.status == 200) JsonParser.parseString(reply.body.also { JsonDepth.enforce(it.toByteArray(Charsets.UTF_8)) }).asJsonObject else null
    }.getOrNull()

    private fun poll() {
        val gson = com.google.gson.Gson()
        @Suppress("UNCHECKED_CAST") fun list(json: com.google.gson.JsonObject?, key: String) =
            json?.getAsJsonArray(key)?.map { gson.fromJson(it, Map::class.java) as Map<String, Any?> } ?: emptyList()
        // Runs are read only while something may change (the list can come from storage); otherwise the last list is reused.
        if (runsMoving || !node.engine.idle() || node.toolBroker.busy()) runs = list(get("/api/conversations/runs"), "runs")
        runsMoving = runs.any { it["state"] !in setOf("COMPLETED", "FAILED", "CANCELLED") } || !node.engine.idle()
        // Model task and download come from their light views, not the full library (RAM assessments for every model).
        val events = watch.observe(runs, list(get("/api/admin/tool-approvals"), "approvals"), node.modelTask.view(), node.control.modelRepository.downloadView())
        if (!node.foreground) events.forEach(::post)
    }

    private fun post(event: NodeEvent) {
        val open = NodeIntents.open(context)
        val hidden = Notification.Builder(context, event.channel).setSmallIcon(R.drawable.node_icon).setContentTitle(event.title).build()
        val notification = Notification.Builder(context, event.channel).setSmallIcon(R.drawable.node_icon).setContentTitle(event.title)
            .setContentText(event.text).setStyle(Notification.BigTextStyle().bigText(event.text)).setContentIntent(open).setAutoCancel(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE).setPublicVersion(hidden).build()
        val id = synchronized(ids) { if (ids.size > 500) ids.clear(); ids.getOrPut(event.key) { FIRST_ID + ids.size % SLOTS } }  // one notification per run or task, updated in place
        runCatching { manager.notify(id, notification) }   // denied notification permission: nothing to show, no failure
    }

    override fun close() { timer.shutdownNow() }
    companion object {
        private const val FIRST_ID = 100; private const val SLOTS = 50   // id 1 is the service's own notification
        /** Removes event notifications only; the running-service notification stays. */
        fun clear(context: Context) { val manager = context.getSystemService(NotificationManager::class.java); (FIRST_ID until FIRST_ID + SLOTS).forEach(manager::cancel) }
    }
}
