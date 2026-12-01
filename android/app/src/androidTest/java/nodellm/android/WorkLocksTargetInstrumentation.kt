package nodellm.android

import android.app.Activity
import android.app.Instrumentation
import android.net.wifi.WifiManager
import android.os.Bundle
import android.os.PowerManager
import com.google.gson.Gson

/** Test APK only: acquire/close this fixture's handles; no inference, screen lock or network-capability claim. */
class WorkLocksTargetInstrumentation : Instrumentation() {
    override fun onCreate(arguments: Bundle?) { super.onCreate(arguments); start() }
    override fun onStart() {
        val report = linkedMapOf<String, Any>("passed" to false, "inferences" to 0, "pid" to android.os.Process.myPid())
        var fixture: WorkLocks? = null
        try {
            runOnMainSync { }
            val node = (targetContext.applicationContext as NodeApplication).node
            check(node.engine.idle() && !node.toolBroker.busy()) { "Work is active; postpone lock test" }
            fixture = WorkLocks(targetContext, node)
            fun field(name: String) = WorkLocks::class.java.getDeclaredField(name).apply { isAccessible = true }.get(fixture)
            val wake = field("wake") as PowerManager.WakeLock
            @Suppress("UNCHECKED_CAST") val wifi = field("wifiLocks") as List<WifiManager.WifiLock>
            val controller = field("controller")!!
            val locks = Class.forName("nodellm.gateway.NodeWork\$Locks").getConstructor(Boolean::class.javaPrimitiveType, Boolean::class.javaPrimitiveType)
                .newInstance(true, true)
            val apply = controller.javaClass.getMethod("apply", locks.javaClass)
            apply.invoke(controller, locks)
            check(wake.isHeld && wifi.isNotEmpty() && wifi.all { it.isHeld })
            report["ownCpuHandleHeld"] = true; report["ownWifiHandlesHeld"] = wifi.size
            fixture.close(); check(!wake.isHeld && wifi.none { it.isHeld })
            apply.invoke(controller, locks)
            WorkLocks::class.java.getDeclaredMethod("update").apply { isAccessible = true }.invoke(fixture)
            check(!wake.isHeld && wifi.none { it.isHeld })
            fixture.close(); report["noAcquireAfterClose"] = true; report["allOwnHandlesReleased"] = true
            check(node.engine.idle()); report["passed"] = true
            report["scope"] = "Own Android wake/WiFi handle lifecycle only; no screen-off/LAN/battery or model-quality proof"
        } catch (error: Throwable) { report["error"] = error.stackTraceToString() }
        finally { runCatching { fixture?.close() } }
        finish(if (report["passed"] == true) Activity.RESULT_OK else Activity.RESULT_CANCELED,
            Bundle().apply { putString("stream", Gson().toJson(report)) })
    }
}
