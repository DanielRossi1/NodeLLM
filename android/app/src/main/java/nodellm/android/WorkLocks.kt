package nodellm.android

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.os.PowerManager
import android.util.Log
import nodellm.gateway.LockController
import nodellm.gateway.NodeWork
import nodellm.gateway.WorkLock
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Keeps the phone awake only as much as serving needs: the CPU while a reply, tool, download or model load is running
 * (so it does not pause with the screen off), and Wi-Fi responsive while the LAN server is up (17 October: in power
 * save the phone stopped answering other devices until it sent traffic itself). The decision is [NodeWork]; the
 * race-free acquire/close is [LockController]; this class only adapts Android locks and samples the signals.
 */
class WorkLocks(context: Context, private val node: NodeRuntime) : AutoCloseable {
    private val timer = Executors.newSingleThreadScheduledExecutor { Thread(it, "nodellm-locks").apply { isDaemon = true } }
    private val wake = context.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "nodellm:work").apply { setReferenceCounted(false) }
    private val wifiManager = context.applicationContext.getSystemService(WifiManager::class.java)
    @Suppress("DEPRECATION") private val wifiLocks = listOfNotNull(
        if (Build.VERSION.SDK_INT >= 29) wifiManager.createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "nodellm:server-foreground") else null,
        wifiManager.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "nodellm:server")).onEach { it.setReferenceCounted(false) }
    private val controller = LockController(listOf(wake.adapter { acquire(10 * 60_000L) }), wifiLocks.map { it.adapter() })

    fun start() { timer.scheduleWithFixedDelay({ runCatching { update() }.onFailure { Log.w("NodeLLM", "Work lock update failed", it) } }, 0, 2, TimeUnit.SECONDS) }

    private fun update() = controller.apply(NodeWork.locks(NodeWork.Signals(node.engine.idle(), node.toolBroker.busy(),
        node.control.modelRepository.downloadView()["state"] as? String, node.modelTask.state, node.server != null)))
        .forEach { Log.w("NodeLLM", "Work lock not applied", it) }

    /** Stops sampling, then closes the controller: an update already running completes first, none acquires after. */
    override fun close() { timer.shutdownNow(); controller.close() }

    private fun PowerManager.WakeLock.adapter(take: PowerManager.WakeLock.() -> Unit) = object : WorkLock {
        override val held get() = isHeld; override fun acquire() = take(); override fun release() = this@adapter.release()
    }
    private fun WifiManager.WifiLock.adapter() = object : WorkLock {
        override val held get() = isHeld; override fun acquire() = this@adapter.acquire(); override fun release() = this@adapter.release()
    }
}
