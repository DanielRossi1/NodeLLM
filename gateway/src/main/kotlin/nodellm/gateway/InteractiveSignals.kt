package nodellm.gateway

/**
 * Signals of interactive work that never enters the global queue, read by background work (the prefix warm-up) so it yields to it.
 * The phone injects the real signals; a host without them uses [NONE].
 */
fun interface InteractiveSignals {
    /** True while a microphone capture is open: recording and voice detection run on the device before any speech job is queued. */
    fun microphoneOpen(): Boolean

    companion object {
        val NONE = InteractiveSignals { false }
    }
}

/**
 * [InteractiveSignals.microphoneOpen] with a settle delay: after the microphone is released it still reads as busy for
 * [settleMillis], so background work does not race the speech-recognition job that is about to be queued from that recording.
 */
class MicrophoneSettle(private val signals: InteractiveSignals, private val settleMillis: Long = SETTLE_MILLIS,
                       private val clock: () -> Long = { System.nanoTime() / 1_000_000L }) {
    @Volatile private var openedAt = Long.MIN_VALUE

    /** True while the microphone is open or was open within the settle delay. Polled by the warm-up; each poll refreshes the state. */
    fun busy(): Boolean {
        val now = clock()
        if (signals.microphoneOpen()) { openedAt = now; return true }
        return openedAt != Long.MIN_VALUE && now - openedAt < settleMillis
    }

    companion object {
        const val SETTLE_MILLIS = 1_000L
    }
}
