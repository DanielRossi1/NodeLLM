package nodellm.android

import android.app.Instrumentation
import android.os.Bundle
import android.os.SystemClock
import com.google.gson.Gson

/**
 * Test task "slider" (arguments: id of a library model, optional context or "max" for the last slider position, dry=true for the preview only): the master path of the Models slider. Reads the
 * preview (GET context-choice), then loads through POST load {contextSize} with the chosen window (default: the slider's default),
 * which saves the manual preset and lets the planner place the weights. Reports preview row, saved preset and the measured load.
 */
object SliderLoadTask {
    fun run(instrumentation: Instrumentation, arguments: Bundle): Map<String, Any?> {
        val node = (instrumentation.targetContext.applicationContext as NodeApplication).node
        val id = arguments.getString("id") ?: error("Missing id")
        val gson = Gson(); val report = linkedMapOf<String, Any?>("id" to id)
        fun call(method: String, path: String, body: String = "") = node.gateway.nativeDispatch(node.master, method, path, "application/json", body.toByteArray())
        arguments.getString("first")?.let { first -> // a resident model first, as in the app: its load goes through the same route with the stored preset
            check(call("POST", "/api/admin/models/$first/load", "{}").status == 202) { "first load refused" }
            awaitLoad(node); report["firstLoaded"] = node.backend.models.firstOrNull()?.id; report["firstAvailableMiB"] = node.modelStorage.availableRam() shr 20; report["firstSnapshot"] = node.backend.memorySnapshot.toString(); report["firstCredit"] = node.modelStorage.releaseCredit(null) shr 20
        }
        val presetBefore = node.modelStorage.preset(id)
        report["presetBefore"] = presetBefore.let { "automatic=${it.automatic} context=${it.contextSize} maximumTokens=${it.generation.maximumTokens} streaming=${it.streaming} kv=${it.kvCache}" }
        val reply = call("GET", "/api/admin/models/$id/context-choice")
        check(reply.status == 200) { "context-choice ${reply.status}: ${reply.body}" }
        @Suppress("UNCHECKED_CAST") val choice = gson.fromJson(reply.body, Map::class.java) as Map<String, Any?>
        @Suppress("UNCHECKED_CAST") val rows = choice["rows"] as List<Map<String, Any?>>
        val wanted = arguments.getString("context")
        val context = if (wanted == "max") (rows.last()["context"] as Number).toInt() else wanted?.toInt() ?: (choice["default"] as Number).toInt()
        report["availableBeforeMiB"] = node.modelStorage.availableRam() shr 20
        report["choice"] = choice - "rows" + ("rowCount" to rows.size)
        val row = rows.firstOrNull { (it["context"] as Number).toInt() == context } ?: error("No slider position for $context")
        report["previewRow"] = row
        if (arguments.getString("dry") == "true") return report   // preview only: nothing is loaded or saved
        val started = call("POST", "/api/admin/models/$id/load", """{"contextSize":$context}""")
        report["loadStatus"] = started.status
        check(started.status == 202) { "load ${started.status}: ${started.body}" }
        val begun = SystemClock.elapsedRealtime()
        awaitLoad(node)
        report["taskState"] = node.modelTask.view()
        report["availableAfterMiB"] = node.modelStorage.availableRam() shr 20
        report["loadMs"] = SystemClock.elapsedRealtime() - begun
        report["presetAfter"] = node.modelStorage.preset(id).let { "automatic=${it.automatic} context=${it.contextSize} maximumTokens=${it.generation.maximumTokens} streaming=${it.streaming} kv=${it.kvCache}" }
        report["loadedContext"] = node.backend.models.firstOrNull()?.contextSize
        report["loadedStreaming"] = node.backend.loadedStreaming
        report["loadSummary"] = node.backend.loadSummary
        if (arguments.getString("keepPreset") != "true") { // the slider load stores the chosen window as the manual preset; put the stored window back
            val stored = node.modelStorage.preset(id)
            node.modelStorage.savePreset(id, stored.copy(automatic = presetBefore.automatic, contextSize = presetBefore.contextSize,
                generation = stored.generation.copy(maximumTokens = presetBefore.generation.maximumTokens)))
        }
        report["memorySnapshot"] = node.backend.memorySnapshot.toString()
        report["weightLoad"] = node.backend.prefetchStats().toString()
        return report
    }

    private fun awaitLoad(node: NodeRuntime) {
        val begun = SystemClock.elapsedRealtime(); val deadline = begun + 20 * 60_000L
        while (node.modelTask.view()["state"] == "LOADING" || SystemClock.elapsedRealtime() - begun < 1500) {
            check(SystemClock.elapsedRealtime() < deadline) { "load timeout" }; Thread.sleep(500)
        }
    }
}
