package nodellm.gateway

import nodellm.core.Role
import java.util.concurrent.Executors

/**
 * Where a tool run executes. Network-bound tools wait on remote peers, so they get a bounded lane of their own:
 * a stalled MCP server or search request never delays local tools (code, questions, skills).
 */
internal enum class ToolLane(val threads: Int, val threadName: String) {
    LOCAL(1, "nodellm-tools"),
    NETWORK(4, "nodellm-tools-net");

    companion object {
        private val NETWORK_TOOLS = setOf(McpFindTool.NAME, McpCallTool.NAME, WebImageSearchTool.NAME, "web.search", "web.fetch") + BrowserTool.PAGE_NAMES
        fun of(tool: String): ToolLane = if (tool in NETWORK_TOOLS) NETWORK else LOCAL

        /** A call to the built-in server runs in-process, so it takes the local lane; a call to any other server waits on the network. */
        fun of(run: ToolRun): ToolLane = if (run.tool == McpCallTool.NAME && BuiltinTools.answersTo(run.arguments["server"].orEmpty())) LOCAL else of(run.tool)
    }
}

/**
 * Worker threads and ready queues, one set per lane. [submit] runs under the broker lock; each task takes
 * the oldest master run of its lane before any client run, as the former single worker did.
 */
internal class ToolLanes(private val lock: Any) : AutoCloseable {
    private val executors = ToolLane.entries.associateWith { lane ->
        Executors.newFixedThreadPool(lane.threads) { task -> Thread(task, lane.threadName).apply { isDaemon = true } }
    }
    private val ready = ToolLane.entries.associateWith { ArrayDeque<ToolRun>() }

    /** Queues [run] on its lane; [work] receives the run the lane takes next. Caller holds the broker lock. */
    fun submit(run: ToolRun, work: (ToolRun) -> Unit) {
        val lane = ToolLane.of(run)
        val queue = ready.getValue(lane)
        queue.addLast(run)
        executors.getValue(lane).execute {
            val next = synchronized(lock) { (queue.firstOrNull { it.identity.role == Role.MASTER } ?: queue.first()).also { queue.remove(it) } }
            work(next)
        }
    }

    /** Stops the lane threads; a run blocked in I/O ends when its call returns, and its cancelled() is already true. */
    override fun close() { executors.values.forEach { it.shutdownNow() } }
}
