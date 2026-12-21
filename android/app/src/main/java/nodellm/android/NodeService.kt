package nodellm.android

import nodellm.gateway.TlsAddressRenewal
import android.app.*
import android.content.Intent
import android.os.IBinder
import nodellm.gateway.ServiceStartup
import nodellm.gateway.failWaiting

class NodeService : Service() {
    private val node get() = (application as NodeApplication).node
    @Volatile private var stopped = false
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
        try { startForeground(1, notification) }
        catch (error: RuntimeException) {
            // Android refuses a foreground start from the background (Android 12+) or without the service permission: end cleanly
            // instead of crashing the process; opening the app starts the node again.
            android.util.Log.e("NodeLLM", "Foreground start refused", error)
            node.status = "Android did not allow the node to start in the background. Open NodeLLM to start it."
            stopped = true; stopSelf(); return
        }
        notifier = EventNotifier(this, node).also { it.start() }
        locks = WorkLocks(this, node).also { it.start() }
        node.thermal.start()   // publishes the thermal band to the native decode loop
        Thread({ ServiceStartup.run(::startServer, ::serverFailed, ::restoreModel) }, "nodellm-server-start").start()
    }

    private var addressWatch: AddressChangeWatch? = null
    private val tlsRenewalExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { task -> Thread(task, "nodellm-tls-renewal").apply { isDaemon = true } }

    /** False when the service was stopped before the server came up. */
    private fun startServer(): Boolean {
        val tls = TlsIdentity(node)
        val server = AndroidServer(node, certificateFingerprint = tls.fingerprint())
        server.setServerSocketFactory(tls.serverSocketFactory())
        val renewal = TlsAddressRenewal(tls, node::addresses, tlsRenewalExecutor,
            onRenewed = { fingerprint ->
                server.certificateFingerprint = fingerprint; node.notifyUi()
                android.util.Log.i("NodeLLM", "TLS certificate renewed for new local addresses; fingerprint $fingerprint")
            },
            onFailed = { android.util.Log.w("NodeLLM", "TLS certificate renewal failed; the previous certificate stays: ${it.javaClass.simpleName}: ${it.message}") })
        server.onLocalAddressesChanged = { renewal.requestCheck() }
        synchronized(this) {
            if (stopped) return false
            server.start(ConnectionLimits.IDLE_READ_MILLIS, false)
            node.server = server
            addressWatch = AddressChangeWatch(this, renewal::requestCheck).also { it.start() }
            node.status = "HTTPS server running"
            android.util.Log.i("NodeLLM", "HTTPS addresses: ${node.urls().joinToString(", ")}")
        }
        return true
    }

    private fun serverFailed(error: Exception) {
        node.status = if (error is java.net.BindException) "HTTPS port ${node.serverPort} is in use. Choose another port in server settings, then stop and start the node."
            else "Server unavailable: ${error.javaClass.simpleName}"
        android.util.Log.e("NodeLLM", "HTTPS startup failed", error)
        node.notifyUi()
    }

    /** Runs whether or not the server started: the phone's own chat does not need it. */
    private fun restoreModel(serverRunning: Boolean) {
        if (stopped || node.backend.models.isNotEmpty() || !node.modelTask.begin("LOADING", "Restoring model…")) return
        try {
            val restored = node.modelStorage.restore()
            node.modelTask.finish(success = listOfNotNull(if (restored) "Model restored." else "No model selected.", node.modelStorage.loadNotice).joinToString(" "))
            // Requests parked during the restore are served by the engine once it loads; without a model they end with the reason.
            if (node.backend.models.isEmpty()) node.engine.failWaiting(node.modelStorage.loadNotice ?: nodellm.core.ParkedModelWake.NO_REMEMBERED_MODEL)
        } catch (error: Exception) {
            node.modelTask.finish(error.message ?: "Model restore failed")
            // A failed restore must not leave parked master requests to time out silently: they get the reason.
            node.engine.failWaiting(nodellm.core.ParkedModelWake.loadFailure(error.message))
            if (serverRunning) node.status = "HTTPS running · model restore failed"
            android.util.Log.e("NodeLLM", "Model restore failed", error)
        } finally { node.notifyUi() }
    }

    /** Restarted by Android if its process is killed (the model is restored, interrupted requests are not replayed). */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == NodeShutdown.ACTION_STOP) { NodeShutdown.perform(this, node); return START_NOT_STICKY }
        return if (stopped) START_NOT_STICKY else START_STICKY
    }
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onDestroy() {
        addressWatch?.close(); tlsRenewalExecutor.shutdown()
        notifier?.close(); locks?.close(); node.thermal.close()
        node.control.modelRepository.pauseDownload()
        runCatching { node.keys.flush() }
        synchronized(this) { stopped = true; node.server?.stop(); node.server = null }
        node.status = "Server stopped"
        super.onDestroy()
    }
}
