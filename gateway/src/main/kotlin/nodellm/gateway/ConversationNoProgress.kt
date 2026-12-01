package nodellm.gateway

import nodellm.core.*

/** Calls that run nothing do not use the call budget. A streak of them closes the tools; in Work an identical code run with no
 *  file change since its last success is answered with that result instead of running again. */
internal object ConversationNoProgress {
    /** A call that ran nothing: counted in the no-progress streak, never in the call budget. Call inside the run update. */
    fun idle(run: ConversationRun) {
        run.progress.idle++
        if (run.progress.idle >= ConversationGuards.IDLE_LIMIT && !run.toolsClosed) {
            run.toolsClosed = true
            run.event("tools_closed", mapOf("reason" to "No progress: ${run.progress.idle} calls in a row ran nothing"))
        }
    }

    /** An executed call ends the streak. Call inside the run update. */
    fun ran(run: ConversationRun) { run.progress.idle = 0 }

    /** The answer for an identical Work code run without a file change since its last success; null when it must run. */
    fun repeatedRun(run: ConversationRun, key: String): String? {
        val (changeMark, previous) = run.progress.codeResults[key] ?: return null
        return if (changeMark == run.progress.lastChange) "No files changed since the last identical run; the result is the same: $previous"
            else null
    }

    /** Remembers a successful Work code run with the change mark it ran under. Call inside the run update, after the progress record. */
    fun remember(run: ConversationRun, key: String, call: ToolCall, failed: Boolean, output: String) {
        if (failed || run.project == null || !CodeRunTool.isCodeTool(call.name)) return
        val last = output.lineSequence().map { it.trim() }.lastOrNull { it.isNotEmpty() }.orEmpty().take(200)
        run.progress.codeResults[key] = run.progress.lastChange to last.ifEmpty { "no output" }
    }
}
