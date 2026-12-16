package nodellm.gateway

/**
 * The single thread sweep at a time. [claim] holds the slot for one model while its setup runs; a setup that throws releases
 * the slot before the error propagates, so a failed start never blocks later sweeps. [release] ends the claim and returns the
 * model parked while the slot was busy, if any. No platform imports: the Android adapter owns the threads.
 */
class SweepSlot {
    private val lock = Any()
    private var holder: String? = null
    private var parked: String? = null

    /** The model whose sweep holds the slot, or null when none does. */
    fun holder(): String? = synchronized(lock) { holder }

    /**
     * Claims the slot for [id] and runs [setup] inside the claim. Returns false without running [setup] when another sweep
     * holds the slot; [id] is then parked to start after that sweep ends.
     */
    fun claim(id: String, setup: () -> Unit): Boolean {
        synchronized(lock) {
            if (holder != null) { parked = id; return false }
            holder = id
        }
        try {
            setup()
        } catch (error: Throwable) {
            release()
            throw error
        }
        return true
    }

    /** Ends the claim and returns the parked model, clearing it. The sweep calls this when it finishes. */
    fun release(): String? = synchronized(lock) {
        holder = null
        parked.also { parked = null }
    }
}
