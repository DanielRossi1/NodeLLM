package nodellm.android

import android.app.Instrumentation
import android.os.Bundle
import android.os.SystemClock

/**
 * Test task "poolrace" (arguments: id, loads=10, cycles=10, tokens=12): stress of the cancel path of the persistent compute pool.
 * Phase 1: load the model and send a chat request at once, so it cancels the prefix warm-up that the load started (the crash
 * seen with a hybrid 2B model). Phase 2: send a request, cancel it mid-generation and resend immediately. Pass = every run ends
 * COMPLETED or CANCELLED (FAILED only for the token cap) and the process survives; a native crash kills the process, so the report is then missing.
 */
object PoolRaceTask {
    fun run(instrumentation: Instrumentation, arguments: Bundle): Map<String, Any?> {
        val node = (instrumentation.targetContext.applicationContext as NodeApplication).node
        val id = arguments.getString("id") ?: node.modelStorage.activeId() ?: error("No active model")
        val tokens = arguments.getString("tokens")?.toInt() ?: 64
        val tolerated = "limit"  // a model that opens a tool call and hits the small token cap fails cleanly, which is not an engine fault
        val states = linkedMapOf<String, Int>()
        fun count(run: Map<String, Any?>) { val state = run["state"].toString(); states.merge(state, 1, Int::plus); check(state != "INTERRUPTED" && (state != "FAILED" || run["error"].toString().contains(tolerated))) { "run ended $state: $run" } }
        val loads = arguments.getString("loads")?.toInt() ?: 10
        // A fresh empty prefix cache per load: the warm-up must really prefill (about 1200 tokens) when the request arrives and cancels it.
        val original = node.backend.prefix.directory
        try {
            repeat(loads) { index ->
                val fresh = java.io.File(instrumentation.targetContext.cacheDir, "poolrace-$index").also { it.deleteRecursively() }
                node.backend.prefix.directory = fresh
                loadWhenIdle(node, id)
                val run = ChatTask.admit(node, "Say hello in one short sentence. /no_think", tokens) ?: error("not admitted: ${ChatTask.lastRejection?.body}")
                count(ChatTask.await(node, run))
                fresh.deleteRecursively()
            }
        } finally { node.backend.prefix.directory = original }
        val cycles = arguments.getString("cycles")?.toInt() ?: 10
        repeat(cycles) { index ->
            val first = ChatTask.admit(node, "Write a long story about a lighthouse keeper. /no_think", 256) ?: error("not admitted")
            SystemClock.sleep(150L + 250L * (index % 5))
            ChatTask.cancel(node, first)
            val second = ChatTask.admit(node, "Say hello in one short sentence. /no_think", tokens) ?: error("resend not admitted")
            count(ChatTask.await(node, first)); count(ChatTask.await(node, second))
        }
        return linkedMapOf("id" to id, "loads" to loads, "cycles" to cycles, "states" to states)
    }

    /** A run reports its end slightly before the node's activity gate opens; a load issued in between is refused as busy. */
    private fun loadWhenIdle(node: NodeRuntime, id: String) {
        val deadline = SystemClock.elapsedRealtime() + 15_000
        while (true) {
            try { node.modelStorage.load(id); return }
            catch (busy: nodellm.gateway.NodeBusy) { if (SystemClock.elapsedRealtime() > deadline) throw busy; SystemClock.sleep(200) }
        }
    }
}
