package nodellm.android

import android.app.*
import android.content.Intent
import android.os.IBinder
import nodellm.gateway.failWaiting

class NodeService : Service() {
    private val node get() = (application as NodeApplication).node
    private var stopped = false
    private var notifier: EventNotifier? = null
    private var locks: WorkLocks? = null
    override fun onCreate() {
        super.onCreate()
        val notifications = getSystemService(NotificationManager::class.java)
        notifications.createNotificationChannel(NotificationChannel("node", "AI node", NotificationManager.IMPORTANCE_LOW))
        val open = NodeIntents.open(this)
        // Closing the app keeps the node serving; "Stop" here (or in Status) is the explicit way to end everything.
        val stop = PendingIntent.getService(this, 1, Intent(this, NodeService::class.java).setAction(NodeShutdown.ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(this, "node").setContentTitle("NodeLLM is running")
            .setContentText("Serving chat and the HTTPS API, also with the app closed").setSmallIcon(R.drawable.node_icon)
            .setContentIntent(open).setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Stop node", stop).build()).build()
        startForeground(1, notification)
        notifier = EventNotifier(this, node).also { it.start() }
        locks = WorkLocks(this, node).also { it.start() }
        node.thermal.start()   // publishes the thermal band to the native decode loop
        Thread({
            try {
                val tls = TlsIdentity(node)
                val server = AndroidServer(node, certificateFingerprint = tls.fingerprint())
                server.makeSecure(tls.context().serverSocketFactory, arrayOf("TLSv1.2"))
                synchronized(this) {
                    if (stopped) return@Thread
                    server.start(ConnectionLimits.IDLE_READ_MILLIS, false)
                    node.server = server
                    node.status = "HTTPS server running"
                    android.util.Log.i("NodeLLM", "HTTPS addresses: ${node.urls().joinToString(", ")}")
                }
                if (node.backend.models.isEmpty() && node.modelTask.begin("LOADING", "Restoring model…")) try {
                    val restored = node.modelStorage.restore()
                    node.modelTask.finish(success = listOfNotNull(if (restored) "Model restored." else "No model selected.", node.modelStorage.loadNotice).joinToString(" "))
                    // Requests parked during the restore are served by the engine once it loads; without a model they end with the reason.
                    if (node.backend.models.isEmpty()) node.engine.failWaiting(node.modelStorage.loadNotice ?: nodellm.core.ParkedModelWake.NO_REMEMBERED_MODEL)
                } catch (error: Exception) {
                    node.modelTask.finish(error.message ?: "Model restore failed")
                    // A failed restore must not leave parked master requests to time out silently: they get the reason.
                    node.engine.failWaiting(nodellm.core.ParkedModelWake.loadFailure(error.message))
                    node.status = "HTTPS running · model restore failed"
                    android.util.Log.e("NodeLLM", "Model restore failed", error)
                } finally { node.notifyUi() }
            } catch (error: Exception) {
                node.status = if (error is java.net.BindException) "HTTPS port ${node.serverPort} is in use. Choose another port in server settings."
                    else "Server unavailable: ${error.javaClass.simpleName}"
                android.util.Log.e("NodeLLM", "HTTPS startup failed", error)
            }
        }, "nodellm-server-start").start()
    }
    /** Restarted by Android if its process is killed (the model is restored, interrupted requests are not replayed). */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == NodeShutdown.ACTION_STOP) { NodeShutdown.perform(this, node); return START_NOT_STICKY }
        return START_STICKY
    }
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onDestroy() {
        notifier?.close(); locks?.close(); node.thermal.close()
        node.control.modelRepository.pauseDownload()
        runCatching { node.keys.flush() }
        synchronized(this) { stopped = true; node.server?.stop(); node.server = null }
        node.status = "Server stopped"
        super.onDestroy()
    }
}
