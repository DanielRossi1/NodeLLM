package nodellm.gateway

import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/**
 * One code run at a time per sandbox process. The sandbox worker is single-threaded and a native run cannot be interrupted, so
 * a runaway run used to hold the worker until the sandbox process died, and every later run waited behind it for its own
 * external timeout. With one run bound at a time, the end of a run (result, timeout or cancel) releases the last binding, the
 * isolated process is stopped, and the next run starts on a fresh process immediately. Waiting is fair and cancellable, and the
 * run's own deadline starts only once it holds the slot.
 */
class SandboxSlot {
    private val permit = Semaphore(1, true)

    /** Blocks until the slot is free. Returns false when [cancelled] became true while waiting; the slot is then not held. */
    fun acquire(cancelled: () -> Boolean): Boolean {
        while (!permit.tryAcquire(50, TimeUnit.MILLISECONDS)) if (cancelled()) return false
        return true
    }

    fun release() = permit.release()
}
