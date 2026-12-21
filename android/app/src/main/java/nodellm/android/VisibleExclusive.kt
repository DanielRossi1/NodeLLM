package nodellm.android

import java.util.concurrent.atomic.AtomicBoolean
import nodellm.gateway.ServiceUnavailable

/**
 * The rule shared by the microphone and camera bridges: Android refuses their use from the background for an app without a
 * matching foreground service, which this app does not declare, so a call runs only while the app is visible ([isVisible],
 * NodeRuntime.visible: started and not stopped). Visible is wider than resumed: a system dialog over the app, such as a
 * permission prompt or the sensor-privacy unblock dialog, pauses the activity but keeps it visible. One call per [device]
 * runs at a time; a second one fails at once.
 */
internal class VisibleExclusive(private val device: String, private val isVisible: () -> Boolean) {
    private val busy = AtomicBoolean(false)

    /** True while a call holds the device: for the microphone, a recording is open. */
    val isHeld: Boolean get() = busy.get()

    fun <T> run(operation: () -> T): T {
        if (!isVisible()) throw ServiceUnavailable("Open NodeLLM on the phone to use the $device.")
        if (!busy.compareAndSet(false, true)) throw ServiceUnavailable("The $device is already in use by another request. Try again in a moment.")
        try { return operation() } finally { busy.set(false) }
    }
}
