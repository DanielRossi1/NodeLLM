package nodellm.android

import java.net.InetAddress
import java.util.concurrent.atomic.AtomicBoolean

/** What the pool and the request path need from one accepted socket. */
interface TrackedConnection {
    val remoteAddress: InetAddress?
    /** True only for the first caller, so the admission slot is returned exactly once. */
    fun markReleased(): Boolean
    /** Ends the current request's read budget; true when the connection must close after this response. */
    fun requestFinished(): Boolean
    /** False once the peer closed its side of the socket (probed without consuming request bytes); true when unknown. */
    fun clientConnected(): Boolean
}

/** Read budget, request count and release flag of one connection; the server's socket handler delegates here. */
class ConnectionState(private val deadline: RequestDeadline, override val remoteAddress: InetAddress?,
                      private val peerOpen: () -> Boolean = { true }) : TrackedConnection {
    private val released = AtomicBoolean(false)
    private var requests = 0

    override fun markReleased(): Boolean = released.compareAndSet(false, true)
    override fun clientConnected(): Boolean = peerOpen()
    override fun requestFinished(): Boolean {
        deadline.release()
        requests++
        return requests >= ConnectionLimits.REQUESTS_PER_CONNECTION
    }
}

/** The connection whose request runs on this thread; serve() runs on the same thread as its socket handler. */
object ActiveConnection {
    private val current = ThreadLocal<TrackedConnection?>()
    fun enter(connection: TrackedConnection) = current.set(connection)
    fun leave() = current.remove()
    /** False when no connection is active, for example when serve() is called directly. */
    fun finishRequest(): Boolean = current.get()?.requestFinished() ?: false
    /** True when the client of the request on this thread may still read the answer, or when that cannot be told. */
    fun clientConnected(): Boolean = current.get()?.clientConnected() ?: true
}
