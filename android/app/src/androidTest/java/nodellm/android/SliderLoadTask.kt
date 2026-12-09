package nodellm.android

import android.app.Instrumentation
import android.os.Bundle
import android.os.SystemClock
import com.google.gson.Gson

/**
 * Test task "slider" (arguments: id of a library model, optional context, dry=true for the preview only): the master path of the Models slider. Reads the
 * preview (GET context-choice), then loads through POST load {contextSize} with the chosen window (default: the slider's default),
 * which saves the manual preset and lets the planner place the weights. Reports preview row, saved preset and the measured load.
 */
object SliderLoadTask {
    fun run(instrumentation: Instrumentation, arguments: Bundle): Map<String, Any?> {
        val node = (instrumentation.targetContext.applicationContext as NodeApplication).node
        val id = arguments.getString("id") ?: error("Missing id")
        val gson = Gson(); val report = linkedMapOf<String, Any?>("id" to id)
        fun call(method: String, path: String, body: String = "") = node.gateway.nativeDispatch(node.master, method, path, "application/json", body.toByteArray())
        report["presetBefore"] = node.modelStorage.preset(id).let { "automatic=${it.automatic} context=${it.contextSize} maximumTokens=${it.generation.maximumTokens} streaming=${it.streaming} kv=${it.kvCache}" }
        val reply = call("GET", "/api/admin/models/$id/context-choice")
        check(reply.status == 200) { "context-choice ${reply.status}: ${reply.body}" }
        @Suppress("UNCHECKED_CAST") val choice = gson.fromJson(reply.body, Map::class.java) as Map<String, Any?>
        @Suppress("UNCHECKED_CAST") val rows = choice["rows"] as List<Map<String, Any?>>
        val context = arguments.getString("context")?.toInt() ?: (choice["default"] as Number).toInt()
        report["choice"] = choice - "rows" + ("rowCount" to rows.size)
        val row = rows.firstOrNull { (it["context"] as Number).toInt() == context } ?: error("No slider position for $context")
        report["previewRow"] = row
        if (arguments.getString("dry") == "true") return report   // preview only: nothing is loaded or saved
        val started = call("POST", "/api/admin/models/$id/load", """{"contextSize":$context}""")
        report["loadStatus"] = started.status
        check(started.status == 202) { "load ${started.status}: ${started.body}" }
        val begun = SystemClock.elapsedRealtime(); val deadline = begun + 20 * 60_000L
        while (node.modelTask.view()["state"] == "LOADING" || SystemClock.elapsedRealtime() - begun < 1500) {
            check(SystemClock.elapsedRealtime() < deadline) { "load timeout" }; Thread.sleep(500)
        }
        report["taskState"] = node.modelTask.view()
        report["loadMs"] = SystemClock.elapsedRealtime() - begun
        report["presetAfter"] = node.modelStorage.preset(id).let { "automatic=${it.automatic} context=${it.contextSize} maximumTokens=${it.generation.maximumTokens} streaming=${it.streaming} kv=${it.kvCache}" }
        report["loadedContext"] = node.backend.models.firstOrNull()?.contextSize
        report["loadedStreaming"] = node.backend.loadedStreaming
        report["loadSummary"] = node.backend.loadSummary
        report["memorySnapshot"] = node.backend.memorySnapshot.toString()
        report["weightLoad"] = node.backend.prefetchStats().toString()
        return report
    }
}
