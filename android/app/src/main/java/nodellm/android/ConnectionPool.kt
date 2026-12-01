package nodellm.android

import fi.iki.elonen.NanoHTTPD
import java.util.Collections
import java.util.concurrent.*

class ConnectionPool : NanoHTTPD.AsyncRunner {
    private val handlers = Collections.newSetFromMap(ConcurrentHashMap<NanoHTTPD.ClientHandler, Boolean>())
    private val admission = ConnectionAdmission()
    // Start workers before queueing connections so long completions do not block control requests.
    private val executor = ThreadPoolExecutor(ConnectionLimits.WORKERS, ConnectionLimits.WORKERS, 30, TimeUnit.SECONDS,
        ArrayBlockingQueue<Runnable>(24), ThreadPoolExecutor.AbortPolicy())
    override fun exec(handler: NanoHTTPD.ClientHandler) {
        if (handler is TrackedConnection && !admission.tryAcquire(handler.remoteAddress)) { handler.close(); return }
        handlers.add(handler)
        try { executor.execute { runIsolated(handler) } }
        catch (_: RejectedExecutionException) { release(handler); handler.close() }
    }
    /**
     * An escaping error must not end the app, so it closes only this connection. Stack overflows keep the worker; other
     * VM errors (such as OutOfMemoryError) are logged and rethrown, because the heap may be unusable.
     */
    private fun runIsolated(handler: NanoHTTPD.ClientHandler) {
        try { handler.run() }
        catch (error: Throwable) {
            handler.close()
            if (error is VirtualMachineError && error !is StackOverflowError) { logConnectionFailure(error); throw error }
            if (error !is Exception) logConnectionFailure(error)
        }
        finally { release(handler) }
    }
    override fun closed(handler: NanoHTTPD.ClientHandler) { release(handler) }
    private fun release(handler: NanoHTTPD.ClientHandler) {
        handlers.remove(handler)
        if (handler is TrackedConnection && handler.markReleased()) admission.release(handler.remoteAddress)
    }
    override fun closeAll() {
        handlers.toList().forEach { it.close() }
        handlers.clear(); executor.shutdownNow()
    }
}
