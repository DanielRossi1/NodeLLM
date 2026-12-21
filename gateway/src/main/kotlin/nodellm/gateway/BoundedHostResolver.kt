package nodellm.gateway

import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** Turns a host name into address literals, preferred first. Implementations may block; callers that must not wait use [BoundedHostResolver]. */
fun interface HostResolver {
    fun resolve(host: String): List<String>
}

/** A lookup missed its deadline. An [InterruptedIOException], the family of the JDK's own socket timeout. */
class HostLookupTimeout(message: String) : InterruptedIOException(message)

/**
 * Name lookup with a deadline. The platform lookup has no timeout of its own, so it runs on a daemon thread and the caller waits
 * at most [timeoutMillis]. A lookup that misses the deadline is abandoned: it finishes, or stays blocked, on its own thread
 * and its result is dropped. Lookups share a fixed pool of [MAXIMUM_CONCURRENT_LOOKUPS] threads, so a resolver that hangs
 * cannot pile up threads; when the pool is saturated the caller fails fast with the same [HostLookupTimeout].
 */
internal class BoundedHostResolver(private val timeoutMillis: Long, private val lookup: (String) -> List<String>) : HostResolver {
    init { require(timeoutMillis > 0) { "A lookup needs a positive timeout" } }

    override fun resolve(host: String): List<String> {
        val pending = try {
            pool.submit(Callable { lookup(host) })
        } catch (_: RejectedExecutionException) {
            throw HostLookupTimeout("Looking up the MCP server host took longer than $timeoutMillis ms: $MAXIMUM_CONCURRENT_LOOKUPS lookups are already pending")
        }
        return try {
            pending.get(timeoutMillis, TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            pending.cancel(true)
            throw HostLookupTimeout("Looking up the MCP server host took longer than $timeoutMillis ms")
        } catch (failure: ExecutionException) {
            throw (failure.cause as? IOException) ?: IOException("The MCP server host could not be resolved")
        }
    }

    companion object {
        /** The most lookups that may run at once, abandoned ones included: a hung resolver holds one of these slots, never more. */
        const val MAXIMUM_CONCURRENT_LOOKUPS = 4

        // No queue: a lookup that finds every thread busy is refused at once instead of waiting behind hung ones.
        private val pool = ThreadPoolExecutor(MAXIMUM_CONCURRENT_LOOKUPS, MAXIMUM_CONCURRENT_LOOKUPS, 30, TimeUnit.SECONDS, SynchronousQueue()) { task ->
            Thread(task, "mcp-resolve").apply { isDaemon = true }
        }.apply { allowCoreThreadTimeOut(true) }
    }
}
