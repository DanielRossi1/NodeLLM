package nodellm.gateway

/** One notification for the phone master: [channel] groups events so each kind can be silenced in Android settings. */
data class NodeEvent(val channel: String, val key: String, val title: String, val text: String)

/**
 * Turns successive snapshots of the master's own state (conversation runs, approvals waiting on the phone, model task,
 * download) into events, once per transition. The first snapshot only primes the state: nothing that happened before
 * the app started is notified. Texts are short previews; the full content stays in the app.
 */
class NodeEventWatch(private val masterUser: String) {
    private val states = mutableMapOf<String, String>()
    private var primed = false

    fun observe(runs: List<Map<String, Any?>>, approvals: List<Map<String, Any?>>, task: Map<String, Any?>?, download: Map<String, Any?>?): List<NodeEvent> {
        val events = mutableListOf<NodeEvent>()
        fun changed(key: String, state: String?): Boolean {
            val before = states.put(key, state ?: ""); return primed && state != null && before != state
        }
        for (run in runs) {
            val id = run["id"] as? String ?: continue; val state = run["state"] as? String
            if (!changed("run:$id", state)) continue
            when (state) {
                "COMPLETED" -> events += NodeEvent(RESPONSES, "run:$id", "Response ready", preview(run["output"] as? String) ?: "The model answered in the chat.")
                "FAILED" -> events += NodeEvent(RESPONSES, "run:$id", "Response not completed", preview(run["error"] as? String) ?: "Open the chat to see what happened.")
                "WAITING_APPROVAL" -> events += NodeEvent(ACTIONS, "run:$id", "Approval needed", "A tool is waiting for your approval in the chat.")
                "WAITING_USER" -> events += NodeEvent(ACTIONS, "run:$id", "The model has a question", "Open the chat to answer it.")
            }
        }
        for (approval in approvals) {   // tools of LAN or API clients that only the phone master can approve
            val id = approval["id"] as? String ?: continue
            if (approval["userId"] == masterUser || !changed("approval:$id", approval["state"] as? String)) continue
            events += NodeEvent(ACTIONS, "approval:$id", "A client is waiting for approval", "Tool ${approval["tool"] ?: "call"}: review it in Administration.")
        }
        val taskState = task?.get("state") as? String
        if (changed("task", taskState) && taskState in setOf("READY", "FAILED"))
            events += NodeEvent(MODELS, "task", if (taskState == "READY") "Model ready" else "Model not loaded", preview(task?.get("message") as? String) ?: "")
        val downloadState = download?.get("state") as? String
        if (changed("download", downloadState) && downloadState in setOf("COMPLETED", "FAILED")) {
            val file = (download?.get("variant") as? Map<*, *>)?.get("path") as? String ?: "Model file"
            events += NodeEvent(MODELS, "download", if (downloadState == "COMPLETED") "Download verified" else "Download failed",
                if (downloadState == "COMPLETED") "$file is in your library. Load it from Models." else preview(download?.get("error") as? String) ?: file)
        }
        // Runs and approvals that left the snapshot are forgotten, so the state stays bounded.
        val present = runs.mapNotNull { (it["id"] as? String)?.let { id -> "run:$id" } } + approvals.mapNotNull { (it["id"] as? String)?.let { id -> "approval:$id" } }
        states.keys.retainAll(present.toSet() + setOf("task", "download"))
        primed = true
        return events
    }

    companion object {
        const val RESPONSES = "responses"; const val ACTIONS = "actions"; const val MODELS = "models"
        /** First line of the answer without reasoning, at most 140 characters. */
        fun preview(text: String?): String? = text?.let(ReasoningText::strip)?.lineSequence()?.map { it.trim() }
            ?.firstOrNull { it.isNotEmpty() && !it.startsWith("```") }?.let { if (it.length > 140) it.take(139) + "…" else it }
    }
}
