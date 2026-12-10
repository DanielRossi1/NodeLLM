package nodellm.android

import android.app.Service
import android.content.Context
import android.content.Intent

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
            runCatching { node.exitListener?.invoke() }                      // close the visible app first
            runCatching { node.control.modelRepository.pauseDownload() }      // resumable later from Models
            runCatching { node.conversations.close() }
            runCatching { node.toolBroker.close() }
            runCatching { node.browserSessions.close() }
            runCatching { node.engine.close() }                               // releases the model and its memory
            runCatching { node.keys.flush() }                                 // usage counters still in the coalescing window
            runCatching { node.server?.stop(); node.server = null }
            node.status = "Node stopped"
            service.stopForeground(Service.STOP_FOREGROUND_REMOVE)
            service.stopSelf()
            Thread.sleep(500)                                                 // let the UI finish closing
            android.os.Process.killProcess(android.os.Process.myPid())        // a real exit: no process left holding RAM
        } catch (error: Throwable) { failed(node, "failed before exit", error) }
    }

    /** Anything before the exit failed: give the claim back so Stop can be pressed again, and say so. */
    private fun failed(node: NodeRuntime, phase: String, error: Throwable) {
        android.util.Log.e("NodeLLM", "Stop node $phase", error)
        node.status = "Stop $phase: ${error.javaClass.simpleName}. Try Stop node again."
        once.release()
    }
}
