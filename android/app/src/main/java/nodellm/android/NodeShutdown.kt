package nodellm.android

import android.app.Service
import android.content.Context
import android.content.Intent
import nodellm.gateway.ShutdownOrder
import nodellm.gateway.ShutdownPhase

/**
 * "Stop node": the only way to stop serving, since closing the app keeps the node running in the background.
 * Running work stops through the engines' orderly close (nothing is replayed, partial text is kept, usage is settled),
 * a download pauses with its partial file, the model memory is released, the app closes and the process ends.
 */
internal object NodeShutdown {
    const val ACTION_STOP = "nodellm.android.STOP_NODE"

    /** From the Status page or the notification: the service performs the stop. */
    fun request(context: Context) { context.startService(Intent(context, NodeService::class.java).setAction(ACTION_STOP)) }

    private val once = nodellm.gateway.StopOnce()

    fun perform(service: Service, node: NodeRuntime) {
        if (!once.claim()) return
        // Thread creation/start can fail before the worker begins: release the claim so another explicit Stop can run.
        try { Thread({ stop(service, node) }, "nodellm-stop").start() }
        catch (error: Throwable) { failed(node, "could not start", error) }
    }

    private fun stop(service: Service, node: NodeRuntime) {
        try {
            // The order is ShutdownPhase's: the server stops accepting work first, running work ends before the model is unloaded,
            // audio goes after the model, usage counters are written last. A failing phase is logged and the rest still run.
            ShutdownOrder.run({ phase -> perform(phase, node) }, { phase, error -> android.util.Log.w("NodeLLM", "Stop node: $phase failed", error) })
            node.status = "Node stopped"
            service.stopForeground(Service.STOP_FOREGROUND_REMOVE)
            service.stopSelf()
            Thread.sleep(500)                                                 // let the UI finish closing
            android.os.Process.killProcess(android.os.Process.myPid())        // a real exit: no process left holding RAM
        } catch (error: Throwable) { failed(node, "failed before exit", error) }
    }

    private fun perform(phase: ShutdownPhase, node: NodeRuntime) {
        when (phase) {
            ShutdownPhase.CLOSE_APP -> node.exitListener?.invoke()            // the visible app, first
            ShutdownPhase.STOP_SERVER -> { val server = node.server; node.server = null; server?.stop() }
            ShutdownPhase.PAUSE_DOWNLOAD -> node.control.modelRepository.pauseDownload()   // resumable later from Models
            ShutdownPhase.CANCEL_WORK -> closeAll({ node.conversations.close() }, { node.toolBroker.close() }, { node.browserSessions.close() })
            ShutdownPhase.UNLOAD_MODEL -> node.engine.close()                 // releases the model and its memory
            ShutdownPhase.RELEASE_AUDIO -> closeAll({ node.speechEngine.close() }, { node.ttsEngine.close() })   // after the model: their queued jobs ended with it
            ShutdownPhase.FLUSH_USAGE -> node.keys.flush()                    // usage counters still in the coalescing window
        }
    }

    /** Attempts every close even when an earlier one fails, then rethrows the first failure so the phase is reported. */
    private fun closeAll(vararg closes: () -> Unit) {
        val failures = closes.mapNotNull { close -> runCatching(close).exceptionOrNull() }
        failures.firstOrNull()?.let { throw it }
    }

    /** Anything before the exit failed: give the claim back so Stop can be pressed again, and say so. */
    private fun failed(node: NodeRuntime, phase: String, error: Throwable) {
        android.util.Log.e("NodeLLM", "Stop node $phase", error)
        node.status = "Stop $phase: ${error.javaClass.simpleName}. Try Stop node again."
        once.release()
    }
}
