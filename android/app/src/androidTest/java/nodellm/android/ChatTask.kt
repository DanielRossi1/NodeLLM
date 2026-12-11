package nodellm.android

import android.app.Instrumentation
import android.os.Bundle
import android.os.SystemClock
import com.google.gson.JsonParser

/**
 * Test task "chat" (arguments: turns as one text per line separated by "||", optional automatic=true, tokens, id): drives the
 * conversation run path the web chat uses, as the master, with the default tools the composer sends and Low thinking effort.
 * Turn n+1 continues the previous run exactly like the UI. With automatic=true the model's preset is switched to Automatic
 * for the run and restored byte for byte afterwards, then the model is reloaded with the restored preset.
 */
object ChatTask {
    private val tools = listOf("skills.read", "user.ask", "data.csv", "documents.read")
    private val terminal = setOf("COMPLETED", "FAILED", "CANCELLED", "INTERRUPTED")

    fun run(instrumentation: Instrumentation, arguments: Bundle): Map<String, Any?> {
        val node = (instrumentation.targetContext.applicationContext as NodeApplication).node
        val storage = node.modelStorage
        val id = arguments.getString("id") ?: storage.activeId() ?: error("No active model")
        val turns = (arguments.getString("turns") ?: error("Missing turns")).split("||")
        val tokens = arguments.getString("tokens")?.toInt()
        val report = linkedMapOf<String, Any?>("id" to id)
        val saved = storage.preset(id)
        val hadPreset = node.modelPresets.contains(id)
        try {
            val context = arguments.getString("context")?.toInt()
            if (arguments.getString("automatic") == "true") storage.savePreset(id, saved.copy(automatic = true))
            else if (context != null) storage.savePreset(id, saved.copy(automatic = false, contextSize = context, streaming = false,
                generation = saved.generation.copy(maximumTokens = minOf(saved.generation.maximumTokens, context / 2))))
            report["before"] = ChatProbe.snapshot()
            if (node.backend.models.isEmpty() || storage.activeId() != id || arguments.getString("reload") == "true") storage.load(id)
            report["preset"] = storage.preset(id).let { "automatic=${it.automatic} context=${it.contextSize} streaming=${it.streaming} kv=${it.kvCache}" }
            report["loadSummary"] = node.backend.loadSummary
            report["afterLoad"] = ChatProbe.snapshot()
            report["memorySnapshot"] = node.backend.memorySnapshot.toString()
            report["contextLoaded"] = node.backend.models.firstOrNull()?.contextSize
            var previous: String? = null
            report["turns"] = turns.mapIndexed { index, text ->
                val started = SystemClock.elapsedRealtime()
                val faults = ChatProbe.snapshot()
                val run = turn(node, text, tokens, previous)
                previous = if (run["state"] == "COMPLETED") run["id"] as String else null
                run + ("wallMs" to SystemClock.elapsedRealtime() - started) + ("turn" to index + 1) + ("probeBefore" to faults) + ("probeAfter" to ChatProbe.snapshot())
            }
        } finally {
            val restoreDeadline = SystemClock.elapsedRealtime() + 600_000
            while (node.operations.snapshot()["busy"] == true && SystemClock.elapsedRealtime() < restoreDeadline) Thread.sleep(500)
            report["restoreBusy"] = node.operations.snapshot().toString()
            if (hadPreset) storage.savePreset(id, saved) else node.modelPresets.remove(id)
            report["presetRestored"] = storage.preset(id) == saved
            if (arguments.getString("automatic") == "true" || arguments.getString("context") != null) runCatching { storage.load(id) }.onFailure { report["restoreError"] = it.toString() }
        }
        return report
    }

    private fun turn(node: NodeRuntime, text: String, tokens: Int?, previous: String?): Map<String, Any?> {
        val id = admit(node, text, tokens, previous) ?: return mapOf("httpStatus" to lastRejection?.status, "reply" to lastRejection?.body)
        return await(node, id)
    }

    /** Last admission the gateway refused (the master chat path), for callers that need the reason. */
    var lastRejection: nodellm.gateway.Reply? = null
        private set

    /** Starts a run through the conversation route the UI uses; null when it is not admitted (see [lastRejection]). */
    fun admit(node: NodeRuntime, text: String, tokens: Int?, previous: String? = null): String? {
        val message = mapOf("role" to "user", "content" to text)
        val parameters = linkedMapOf<String, Any?>("thinkingEffort" to "low", "rollingContext" to true)
        if (tokens != null) parameters["maximumTokens"] = tokens
        val body = linkedMapOf<String, Any?>("messages" to listOf(message), "parameters" to parameters, "tools" to tools)
        if (previous != null) body["previousRun"] = previous
        val admitted = node.gateway.nativeDispatch(node.master, "POST", "/api/conversations/runs", "application/json", com.google.gson.Gson().toJson(body).toByteArray())
        lastRejection = if (admitted.status == 202) null else admitted
        return if (admitted.status == 202) JsonParser.parseString(admitted.body).asJsonObject["id"].asString else null
    }

    fun cancel(node: NodeRuntime, id: String) { node.gateway.nativeDispatch(node.master, "DELETE", "/api/conversations/runs/$id", "application/json", ByteArray(0)) }

    fun await(node: NodeRuntime, id: String): Map<String, Any?> {
        val gson = com.google.gson.Gson()
        val deadline = SystemClock.elapsedRealtime() + 40 * 60_000L
        while (true) {
            val reply = node.gateway.nativeDispatch(node.master, "GET", "/api/conversations/runs/$id", "application/json", ByteArray(0))
            @Suppress("UNCHECKED_CAST") val run = gson.fromJson(reply.body, Map::class.java) as Map<String, Any?>
            if (run["state"] in terminal) return run
            if (SystemClock.elapsedRealtime() > deadline) { cancel(node, id); error("turn timeout") }
            Thread.sleep(500)
        }
    }
}
