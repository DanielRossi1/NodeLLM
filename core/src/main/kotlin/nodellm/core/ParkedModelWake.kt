package nodellm.core

import java.util.concurrent.atomic.AtomicBoolean

/**
 * Starts the remembered model for master requests parked without a model. Each outcome is reported through [fail] or
 * [log]: a remembered model is missing, a load failed for good, or the node stayed busy past [waitMillis].
 * [start] runs the work off the caller's thread; [load] loads the chosen registration.
 * A switch refused for now ([transient]) or a load already running ([loadBusy]) is retried every [POLL_MILLIS]; a wake
 * that finds a model loaded meanwhile leaves the owner's choice alone. Only one wake runs at a time.
 */
class ParkedModelWake(private val remembered: RememberedModel, private val registered: () -> List<LocalModel>,
                      private val loadBusy: () -> Boolean, private val start: (() -> Unit) -> Unit,
                      private val load: (LocalModel) -> Unit, private val fail: (String) -> Unit,
                      private val log: (String) -> Unit,
                      private val transient: (Throwable) -> Boolean = { false },
                      private val loaded: () -> Boolean = { false },
                      private val waitMillis: Long = 600_000,
                      private val clock: () -> Long = System::nanoTime,
                      private val pause: (Long) -> Unit = { Thread.sleep(it) }) {
    private val running = AtomicBoolean(false)

    fun wake() {
        log("parked master request: wake requested")
        if (!running.compareAndSet(false, true)) { log("parked master request: a wake is already running; the request joins it"); return }
        start { try { attempt() } finally { running.set(false) } }
    }

    private fun attempt() {
        val deadline = clock() + waitMillis * 1_000_000L
        var waited = false
        while (true) {
            if (loadBusy()) {
                if (!waited) log("parked master request: a model change is running; the request starts when it finishes")
                waited = true
                if (clock() >= deadline) { fail(BUSY_MESSAGE); return }
                pause(POLL_MILLIS); continue
            }
            if (waited && loaded()) { log("parked master request: a model was loaded meanwhile; the remembered model is not loaded"); return }
            val target = remembered.target(registered())
            if (target == null) {
                log("parked master request: no remembered model is registered")
                fail(NO_REMEMBERED_MODEL); return
            }
            log("parked master request: loading remembered model ${target.fileName}")
            try { load(target); return } catch (error: Throwable) {
                if (transient(error) && clock() < deadline) {
                    log("parked master request: load refused for now (${error.message}); retrying")
                    pause(POLL_MILLIS); continue
                }
                log("parked master request: remembered model load failed: ${error.message}")
                fail(loadFailure(error.message)); return
            }
        }
    }

    companion object {
        const val NO_REMEMBERED_MODEL = "No model was chosen before, so none was loaded. Load a model from Models, then send the message again."
        const val BUSY_MESSAGE = "The node stayed busy with other work or a model change, so no model was loaded. Load a model from Models, then send the message again."
        const val POLL_MILLIS = 250L
        /** Reason sent to parked requests when the remembered model cannot be loaded (boot restore or wake). */
        fun loadFailure(reason: String?): String = "The remembered model could not be loaded: ${reason ?: "unknown error"}. " +
            "Load a model from Models, then send the message again."
    }
}
