package nodellm.gateway

import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** What mcp.tools shows: tools, resources and prompts of the enabled servers, plus one notice per server that could not answer. */
data class McpDiscovery(val tools: List<Pair<McpServers.Server, McpClient.Tool>>,
                        val resources: List<Pair<McpServers.Server, McpClient.Resource>>,
                        val prompts: List<Pair<McpServers.Server, McpClient.Prompt>>,
                        val notices: List<String>)

/** One parallel pass over the enabled servers under one deadline; a server that misses it is named, not waited for. */
internal class McpDiscoverer(private val servers: McpServers) {
    private class Listing(val server: McpServers.Server, val tools: List<McpClient.Tool> = emptyList(),
                          val resources: List<McpClient.Resource> = emptyList(), val prompts: List<McpClient.Prompt> = emptyList(), val notice: String? = null)

    fun run(): McpDiscovery {
        val listings = McpDiscoveryPool.runWithin(servers.all().filter { it.enabled }, servers.discoveryDeadlineMillis, { listingOf(it) }) { server ->
            servers.holdUnreachable(server.id); Listing(server, notice = servers.unavailableNotice(server.id, server.name))
        }
        return McpDiscovery(tools = listings.flatMap { l -> l.tools.map { l.server to it } },
            resources = listings.flatMap { l -> l.resources.map { l.server to it } }, prompts = listings.flatMap { l -> l.prompts.map { l.server to it } },
            notices = listings.mapNotNull { it.notice })
    }

    private fun listingOf(server: McpServers.Server): Listing = try {
        val tools = servers.tools(server.id).filter { it.name !in server.disabledTools }
        val found = servers.extrasOf(server)
        Listing(server, tools, found.resources, found.prompts)
    } catch (error: McpUnavailable) { Listing(server, notice = error.message)
    } catch (error: IllegalArgumentException) { Listing(server, notice = "server ${server.name} not used: ${error.message}")
    } catch (error: Exception) { Listing(server, notice = servers.unavailableNotice(server.id, server.name)) }
}

/** Runs one task per item in parallel, waiting at most [deadlineMillis] in total; an item that misses it gets [late]. */
internal object McpDiscoveryPool {
    private val pool: ExecutorService = Executors.newCachedThreadPool { task -> Thread(task, "mcp-discovery").apply { isDaemon = true } }

    fun <T, R> runWithin(items: List<T>, deadlineMillis: Long, work: (T) -> R, late: (T) -> R): List<R> {
        val pending = items.map { item -> item to pool.submit(Callable { work(item) }) }
        val end = System.nanoTime() + deadlineMillis * 1_000_000L
        return pending.map { (item, future) ->
            try { future.get(maxOf(0L, end - System.nanoTime()), TimeUnit.NANOSECONDS) }
            // A late task is not cancelled: an interrupt would count as a server failure, and its result still refreshes the cache.
            catch (_: TimeoutException) { late(item) }
            catch (_: ExecutionException) { late(item) }
        }
    }
}
