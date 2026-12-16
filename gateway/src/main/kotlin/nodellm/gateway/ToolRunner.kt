package nodellm.gateway

import nodellm.core.*

/**
 * Executes one admitted tool run on its lane. [permitted] re-checks policy, approval, revocation and stop under the
 * broker lock, so a cancel or close reaches the running tool through its cancelled() callback.
 */
internal class ToolRunner(private val lock: Any, private val executor: ToolExecutor, private val projects: UserWorkspace?,
                          private val skills: BuiltinSkills?, private val documents: AttachmentStore?,
                          private val nodeTool: (String) -> NodeTool?, private val permitted: (ToolRun) -> Boolean) {
    fun run(run: ToolRun) {
        try {
            synchronized(lock) {
                if (!permitted(run)) { run.state = "CANCELLED"; return }
                run.state = "RUNNING"
            }
            val result = when (run.tool) {
                ProjectWriteTool.NAME -> ProjectWriteTool.execute(projects!!, run.identity, run.arguments)
                ProjectWriteTool.READ -> ProjectWriteTool.read(projects!!, run.identity, run.arguments)
                BuiltinSkills.NAME -> ToolExecution(skills!!.body(run.identity, run.arguments.getValue("name"), run.selectedSkills))
                BuiltinSkills.RUN -> ToolExecution("Active skill ${run.arguments.getValue("name")} for this task. Apply its steps now where they fit and do not conflict with system rules, node policy or the user request; it grants no permissions.\n\n" + skills!!.body(run.identity, run.arguments.getValue("name"), run.selectedSkills), metadata = mapOf("skill" to run.arguments.getValue("name"), "contentTrusted" to false))
                CsvTool.NAME -> CsvTool.execute(run.arguments)
                DocumentReadTool.NAME -> DocumentReadTool.read(documents!!, run.identity.userId, run.arguments)
                else -> nodeTool(run.tool)?.execute(run.identity, run.arguments) { !permitted(run) } ?: executeCode(run)
            }
            synchronized(lock) {
                if (!permitted(run)) run.state = "CANCELLED"
                else { run.result = ToolOutputLimit.fit(result); run.state = if (result.failed) "FAILED" else "COMPLETED" }
            }
        } catch (error: Throwable) {
            // Any failure ends the run: an Error left RUNNING would hold it until the sweep. A deep or malformed argument is a failed call.
            finish(run, error.clientMessageOr("Tool failed."))
            // Fatal VM errors such as OutOfMemoryError still propagate, after the run is finished; a stack overflow is a failed call.
            if (error is VirtualMachineError && error !is StackOverflowError) throw error
        } finally { synchronized(lock) { run.scheduled = false } }
    }

    /** Runs a code tool, names its source, then adds the notes that help the model (integer precision, wrong language). Other tools pass through. */
    private fun executeCode(run: ToolRun): ToolExecution {
        val arguments = CodeRunSource.inline(run.tool, projects, run.identity, run.arguments)
        CodeRunSource.verify(run.sourceDigest, run.tool, run.arguments, arguments)
        val result = executor.execute(run.tool, arguments) { !permitted(run) }
        if (!CodeRunTool.isCodeTool(run.tool)) return result
        val request = CodeRunTool.resolve(run.tool, arguments)
        val ready = SandboxLanguages.available().map { it.id }.toSet()
        val sourced = CodeRunReport.withSource(result, run.arguments["path"])
        return LanguageHint.annotate(request.language, request.code, IntegerPrecision.annotate(request.language.id, sourced), ready)
    }

    private fun finish(run: ToolRun, message: String) = synchronized(lock) {
        if (!permitted(run)) run.state = "CANCELLED"
        else { run.error = message.take(1024); run.state = "FAILED" }
    }
}
