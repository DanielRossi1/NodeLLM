package nodellm.android

import android.content.Context
import android.content.Intent
import android.os.Bundle
import com.google.gson.Gson
import com.google.gson.JsonParser
import nodellm.core.Channel
import nodellm.core.ModelPreset
import nodellm.core.TuningPolicy
import nodellm.gateway.adminJobs

/**
 * Test task: observes the master's thread tuning on the live node. When the active preset has automatic threads off and
 * "enableAutomaticThreads" is true, the flag is set for this run only and restored in a finally block (with a reload).
 * It waits for a sweep, submits one master request during it, and records the status history until the sweep ends.
 */
object TuningWatch {
    fun run(context: Context, node: NodeRuntime, arguments: Bundle): Map<String, Any?> {
        val id = node.modelStorage.activeId() ?: error("Load the master model first")
        val original = node.modelStorage.preset(id)
        // The instrumentation ends by stopping the app process, so the node runs here as in the other smoke paths.
        context.startForegroundService(Intent(context, NodeService::class.java))
        waitForModel(node)
        if (arguments.getString("probe") == "true") return mapOf("rawBench" to (1..3).map { NativeTuningHost(node.backend, context, { false }, node.backend.stamp()).bench(TuningPolicy.PROMPT_TOKENS, TuningPolicy.DECODE_TOKENS).toList() })
        val enable = arguments.getString("enableAutomaticThreads") == "true" && !original.automaticThreads
        val presetBefore = mapOf("automaticThreads" to original.automaticThreads)
        if (!enable) return mapOf("presetBefore" to presetBefore, "note" to "automatic threads not enabled", "result" to observe(node, arguments))
        val result = try {
            applyPreset(node, id, original.copy(automaticThreads = true))
            waitForModel(node)
            observe(node, arguments)
        } finally {
            val restored = runCatching { applyPreset(node, id, original); waitForModel(node) }
            check(restored.isSuccess) { "Preset restore failed: ${restored.exceptionOrNull()}" }
        }
        return mapOf("presetBefore" to presetBefore, "presetDuringRun" to mapOf("automaticThreads" to true), "presetRestored" to true, "result" to result)
    }

    private fun applyPreset(node: NodeRuntime, id: String, preset: ModelPreset) {
        val body = Gson().toJson(preset).toByteArray()
        check(node.gateway.nativeDispatch(node.master, "PUT", "/api/admin/models/$id/preset", "application/json", body).status == 200) { "Preset update refused" }
        // A load of the already-active model may be a no-op; unloading first makes the new preset take effect.
        node.modelStorage.unload()
        node.modelStorage.load(id)
    }

    private fun waitForModel(node: NodeRuntime) {
        val deadline = System.nanoTime() + 180_000_000_000L
        while (node.backend.models.isEmpty()) { check(System.nanoTime() < deadline) { "Model not loaded: ${node.status}" }; Thread.sleep(500) }
    }

    /** The same inputs the tuner's thermal gate reads: PowerManager status and headroom, and the CPU sensors. */
    private fun thermalInputs(node: NodeRuntime): Map<String, Any?> {
        val power = node.context.getSystemService(android.os.PowerManager::class.java)
        val cpu = NodeTemperatures(node.context).snapshot(null).filter { it["available"] == true && (it["name"] as? String).orEmpty().contains("cpu", true) }
        return mapOf("status" to power.currentThermalStatus, "headroom10s" to power.getThermalHeadroom(10).toDouble(),
            "cpuSensors" to cpu.map { mapOf("name" to it["name"], "celsius" to it["celsius"]) })
    }

    private fun observe(node: NodeRuntime, arguments: Bundle): Map<String, Any?> {
        val waitMinutes = arguments.getString("waitMin")?.toLong() ?: 15L
        val history = mutableListOf<Map<String, Any?>>()
        val started = System.nanoTime()
        fun elapsedMs() = (System.nanoTime() - started) / 1_000_000
        fun tuning(): Map<String, Any?> = node.control.snapshot()["threadTuning"] as Map<String, Any?>
        fun waitUntil(limitMs: Long, condition: () -> Boolean) {
            val deadline = System.nanoTime() + limitMs * 1_000_000
            var last: Any? = null
            while (!condition()) {
                check(System.nanoTime() < deadline) { "Timed out; status ${tuning()}" }
                val state = tuning()["state"]
                val pair = listOf(state, tuning()["stopReason"])
                if (pair != last) { history += mapOf("atMs" to elapsedMs(), "state" to state, "stopReason" to tuning()["stopReason"]); last = pair }
                Thread.sleep(500)
            }
        }
        val thermal = thermalInputs(node)
        // A sweep that ends at once (thermal gate, yield, no candidate) is reported with its stop reason instead of waiting.
        waitUntil(waitMinutes * 60_000L) { tuning()["state"] == "measuring" || tuning()["stopReason"] != null || tuning()["state"] == "tuned" }
        val sweepSeenAtMs = elapsedMs()
        if (tuning()["state"] != "measuring") return mapOf("thermalInputs" to thermal, "endedWithoutSweep" to tuning(), "history" to history)
        val cpuBefore = BenchEnv.cpuThermalC()
        val body = """{"messages":[{"role":"user","content":"count from one to five. /no_think"}],"parameters":{"temperature":0,"maximumTokens":8}}"""
        val reply = node.gateway.nativeDispatch(node.master, "POST", "/api/jobs", "application/json", body.toByteArray())
        check(reply.status == 202) { "Master job refused: ${reply.status}" }
        val jobId = JsonParser.parseString(reply.body).asJsonObject["id"].asString
        val submittedAtMs = elapsedMs()
        val jobDeadline = System.nanoTime() + 10 * 60_000_000_000L
        while (System.nanoTime() < jobDeadline && node.engine.adminJobs(node.master, Channel.NATIVE).firstOrNull { it["id"] == jobId }?.get("state") != "COMPLETED") Thread.sleep(500)
        val jobs = node.engine.adminJobs(node.master, Channel.NATIVE)
        val job = jobs.firstOrNull { it["id"] == jobId }
        waitUntil(30 * 60_000L) { tuning()["state"] != "measuring" }
        val rawBench = (1..2).map { NativeTuningHost(node.backend, node.context, { false }, node.backend.stamp()).bench(TuningPolicy.PROMPT_TOKENS, TuningPolicy.DECODE_TOKENS).toList() }
        return mapOf("sweepSeenAtMs" to sweepSeenAtMs, "masterSubmittedAtMs" to submittedAtMs, "masterJob" to job?.get("state"),
            "masterCompletionTokens" to job?.get("completionTokens"), "jobs" to jobs.map { mapOf("state" to it["state"], "priority" to it["priority"]) },
            "cpuCBeforeSubmit" to cpuBefore, "cpuCAtEnd" to BenchEnv.cpuThermalC(), "thermalInputs" to thermal, "rawBenchAfterSweep" to rawBench,
            "history" to history, "finalStatus" to tuning(), "totalMs" to elapsedMs())
    }
}
