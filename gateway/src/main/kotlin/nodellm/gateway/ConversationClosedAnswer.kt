package nodellm.gateway

import nodellm.core.*

/** The answer of a run whose closed step still asked for tools: the model's visible text, what the run's own results show, and the gate notes. */
internal object ConversationClosedAnswer {
    fun build(run: ConversationRun, text: String, refusal: String, projectFiles: () -> Set<String>?): String {
        val request = run.request.messages.lastOrNull { it.role == "user" }?.content.orEmpty()
        val notes = ConversationFinalGate.review(run, run.schemas.mapTo(mutableSetOf()) { it.name }, request, text, "", projectFiles).notes
        val done = run.progress.done.map { action -> if (action.paths.isEmpty()) action.tool else "${action.tool} (${action.paths.joinToString(", ")})" }
        val results = if (done.isEmpty()) "No tool completed in this run." else "Completed in this run: ${done.joinToString("; ")}."
        val failed = run.progress.lastRunError?.let { "The last code run did not succeed: $it." }.orEmpty()
        val summary = listOf(results, failed, refusal).filter { it.isNotBlank() }.joinToString(" ")
        return (listOf(text.trim(), summary) + notes).filter { it.isNotBlank() }.joinToString("\n\n")
    }
}
