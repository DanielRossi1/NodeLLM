package nodellm.android

import nodellm.core.MemoryPressure
import nodellm.core.TuningGate

/** Polls [pressure] every [TuningGate.PRESSURE_POLL_MILLIS] on a daemon thread until [stop]; the sweep reads the result between runs. */
class MemoryPressureSampler(private val pressure: MemoryPressure) {
    private val thread = Thread({
        try { while (true) { pressure.poll(); Thread.sleep(TuningGate.PRESSURE_POLL_MILLIS) } } catch (_: InterruptedException) { }
    }, "nodellm-tuning-memory").apply { isDaemon = true }

    fun start() = thread.start()
    fun stop() = thread.interrupt()
}
