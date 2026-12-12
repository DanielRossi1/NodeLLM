package nodellm.android

import android.app.Instrumentation
import android.os.Bundle
import com.google.gson.Gson
import com.google.gson.JsonParser
import nodellm.gateway.ModelSkills

/** In-app probe for built-in tools and the MCP facade through the real Gateway and broker; creates and removes one owned test skill. */
object ToolsProbeTask {
    fun run(instrumentation: Instrumentation, arguments: Bundle): Map<String, Any?> {
        val node = (instrumentation.targetContext.applicationContext as NodeApplication).node
        val gson = Gson(); val report = linkedMapOf<String, Any?>()
        fun dispatch(method: String, path: String, body: Any? = null) = node.gateway.nativeDispatch(node.master, method, path, "application/json", if (body == null) ByteArray(0) else gson.toJson(body).toByteArray())
        fun json(reply: nodellm.gateway.Reply) = JsonParser.parseString(reply.body).asJsonObject
        fun rpc(method: String, params: Map<String, Any?> = emptyMap()): com.google.gson.JsonObject {
            val reply = dispatch("POST", "/mcp", mapOf("jsonrpc" to "2.0", "id" to 1, "method" to method, "params" to params))
            check(reply.status == 200) { "MCP $method HTTP ${reply.status}: ${reply.body.take(300)}" }
            return json(reply)
        }
        fun toolRun(tool: String, args: Map<String, String>): Map<String, Any?> {
            val admitted = dispatch("POST", "/api/tools/runs", mapOf("tool" to tool, "arguments" to args))
            check(admitted.status == 202) { "$tool admission HTTP ${admitted.status}: ${admitted.body.take(300)}" }
            val id = json(admitted)["id"].asString; val deadline = System.currentTimeMillis() + 60_000
            while (System.currentTimeMillis() < deadline) {
                @Suppress("UNCHECKED_CAST") val view = gson.fromJson(dispatch("GET", "/api/tools/runs/$id").body, Map::class.java) as Map<String, Any?>
                if (view["state"] in setOf("COMPLETED", "FAILED", "CANCELLED", "INTERRUPTED")) return view
                if (view["state"] == "WAITING_APPROVAL") dispatch("POST", "/api/admin/tool-approvals/$id", mapOf("allow" to true))
                Thread.sleep(100)
            }
            dispatch("DELETE", "/api/tools/runs/$id"); error("$tool timed out")
        }
        val snapshot0 = json(dispatch("GET", "/api/admin/node"))
        val originalHarness = snapshot0["harnessPrompt"]?.asString ?: nodellm.core.NodeInstructions.HARNESS
        val originalCompaction = snapshot0["compactionEnabled"]?.asBoolean ?: false
        try {
            val savedHarness = dispatch("PUT", "/api/admin/harness-prompt", mapOf("prompt" to "PROBE HARNESS"))
            check(savedHarness.status == 200 && node.backend.harnessPrompt == "PROBE HARNESS") { "harness save failed: ${savedHarness.body.take(200)}" }
            val savedCompaction = dispatch("PUT", "/api/admin/compaction", mapOf("enabled" to true))
            check(savedCompaction.status == 200 && node.backend.compactionEnabled) { "compaction save failed: ${savedCompaction.body.take(200)}" }
            report["settingsProbe"] = "harness+compaction saved in-app"
        } finally {
            dispatch("PUT", "/api/admin/harness-prompt", mapOf("prompt" to originalHarness))
            dispatch("PUT", "/api/admin/compaction", mapOf("enabled" to originalCompaction))
        }
        val init = rpc("initialize", mapOf("protocolVersion" to "2025-06-18"))
        report["mcpInitialize"] = init.getAsJsonObject("result").getAsJsonObject("serverInfo").get("name").asString
        report["definitions"] = node.toolBroker.definitions(node.master).associate { it["id"].toString() to "${it["policy"]}/${it["available"]}" }
        val listed = rpc("tools/list").getAsJsonObject("result").getAsJsonArray("tools").map { it.asJsonObject.get("name").asString }
        report["mcpTools"] = listed
        check("chart.create" in listed) { "MCP list missing chart.create: $listed" }
        val resources = rpc("resources/list").getAsJsonObject("result").getAsJsonArray("resources").map { it.asJsonObject.get("uri").asString }
        report["mcpResources"] = resources; check("node://tools" in resources)
        val prompt = rpc("prompts/get", mapOf("name" to "node-assistant")).getAsJsonObject("result").getAsJsonArray("messages")[0].asJsonObject.getAsJsonObject("content").get("text").asString
        report["mcpPromptStartsNodeLLM"] = prompt.startsWith("You are NodeLLM")

        val chart = """{"type":"bar","title":"Probe","x":["Q1","Q2"],"series":[{"name":"S","values":[1,2]}],"unit":""}"""
        val chartRun = toolRun("chart.create", mapOf("data" to chart))
        report["chartState"] = chartRun["state"]; check(chartRun["state"] == "COMPLETED") { "chart failed: $chartRun" }

        val skillName = "probe-skill-xyz"
        try {
            node.modelSkills.save(ModelSkills.Entry(skillName, "Probe guide.", "Probe step: answer with the word ready.", 1L, node.master.userId, null), node.builtinSkills.reserved())
            val skillRun = toolRun("skills.run", mapOf("name" to skillName, "task" to "probe"))
            report["skillsRunState"] = skillRun["state"]; check(skillRun["state"] == "COMPLETED") { "skills.run failed: $skillRun" }
        } finally { node.modelSkills.remove(skillName, null) }

        val images = toolRun("web.images", mapOf("query" to "red panda", "count" to "1"))
        report["webImagesState"] = images["state"]; report["webImagesError"] = images["error"]?.toString()?.take(300)
        val mcpChart = rpc("tools/call", mapOf("name" to "chart.create", "arguments" to mapOf("data" to JsonParser.parseString(chart))))
        report["mcpChartIsError"] = mcpChart.getAsJsonObject("result").get("isError")?.asBoolean
        check(report["mcpChartIsError"] == false) { "MCP chart failed: $mcpChart" }
        return report
    }

    /** Real self-update flow: GitHub check, consented download+verify, then system installer launch (signature result is Android's). */
    fun updateProbe(instrumentation: Instrumentation, arguments: Bundle): Map<String, Any?> {
        val node = (instrumentation.targetContext.applicationContext as NodeApplication).node
        val control = node.control as AndroidNodeControl
        val updates = control.updates
        updates.checkAsync()
        val deadline = System.currentTimeMillis() + 180_000
        while (System.currentTimeMillis() < deadline && updates.state() in setOf("checking", "idle")) {
            if (updates.state() == "idle" && updates.availableVersion() == null) break
            if (updates.state() == "available") break
            Thread.sleep(500)
        }
        val report = linkedMapOf<String, Any?>(
            "currentVersion" to updates.currentVersion(), "availableVersion" to updates.availableVersion(), "stateAfterCheck" to updates.state())
        if (updates.availableVersion() != null) {
            updates.startAsync()
            val downloadDeadline = System.currentTimeMillis() + 600_000
            while (System.currentTimeMillis() < downloadDeadline && updates.state() in setOf("downloading", "available")) Thread.sleep(500)
            report["stateAfterStart"] = updates.state(); report["progress"] = updates.progress(); report["error"] = updates.error()
        }
        return report
    }

    /** Forces rolling overflow at the loaded context with many long turns (no preset reload) and compaction on, then restores the setting. */
    fun compaction(instrumentation: Instrumentation, arguments: Bundle): Map<String, Any?> {
        val node = (instrumentation.targetContext.applicationContext as NodeApplication).node
        val gson = Gson()
        fun dispatch(method: String, path: String, body: Any? = null) = node.gateway.nativeDispatch(node.master, method, path, "application/json", if (body == null) ByteArray(0) else gson.toJson(body).toByteArray())
        val snapshot = JsonParser.parseString(dispatch("GET", "/api/admin/node").body).asJsonObject
        val original = snapshot["compactionEnabled"]?.asBoolean ?: false
        try {
            check(dispatch("PUT", "/api/admin/compaction", mapOf("enabled" to true)).status == 200 && node.backend.compactionEnabled)
            val filler = "The meeting notes cover scheduling, budgets and staffing. "
            val turns = (listOf(
                "My favourite number is 7319 and the code word is ALPHA-7319. " + filler.repeat(300) + "Remember my favourite number and code word."
            ) + List(10) { filler.repeat(300) + "Continue." } + listOf(
                filler.repeat(300) + "What is my favourite number and code word from earlier?"
            )).joinToString("||")
            val presetId = node.modelStorage.activeId() ?: error("No active model")
            node.modelStorage.savePreset(presetId, node.modelStorage.preset(presetId).copy(automatic = true))
            val bundle = Bundle().apply { putString("turns", turns); putString("tokens", "512"); putString("reload", "true") }
            val report = ChatTask.run(instrumentation, bundle)
            @Suppress("UNCHECKED_CAST") val done = report["turns"] as List<Map<String, Any?>>
            val dropped = done.any { turn ->
                @Suppress("UNCHECKED_CAST") val window = turn["contextWindow"] as? Map<String, Any?> ?: return@any false
                ((window["removedMessages"] as? Number)?.toDouble() ?: 0.0) > 0 || ((window["transportRemovedMessages"] as? Number)?.toDouble() ?: 0.0) > 0
            }
            return mapOf("turnStates" to done.map { it["state"] }, "droppedSomewhere" to dropped,
                "turnErrors" to done.map { it["error"]?.toString()?.take(300) },
                "contextWindows" to done.map { it["contextWindow"]?.toString() },
                "outputs" to done.map { it["output"]?.toString()?.take(200) })
        } finally { dispatch("PUT", "/api/admin/compaction", mapOf("enabled" to original)) }
    }
}
