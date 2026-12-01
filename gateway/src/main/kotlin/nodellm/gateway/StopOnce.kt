package nodellm.gateway

import java.util.concurrent.atomic.AtomicBoolean

/** "Stop node" can be requested twice (notification and Status, or a double tap): only one stop runs at a time.
 *  A stop that fails before the process ends gives the claim back, so the user can always try again. */
class StopOnce {
    private val claimed = AtomicBoolean(false)
    fun claim(): Boolean = claimed.compareAndSet(false, true)
    fun release() { claimed.set(false) }
}
