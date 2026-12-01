package nodellm.gateway

import nodellm.core.*

/** A code.run call in the MiniCPM XML form, as the scripted model writes it. */
internal const val CODE_RUN_CALL = "<function name=\"code.run\"><param name=\"language\">javascript</param><param name=\"code\">print(1)</param></function>"

/** Drives [run] through the real [ConversationDriver] with the fixture's scripted model. Returns the number of executions the broker reached. */
internal fun driveScripted(fixture: ConversationFixture, run: ConversationRun,
                           execution: (Map<String, String>, () -> Boolean) -> ToolExecution = { _, _ -> ToolExecution("1") }): Int {
    var executed = 0
    val broker = ToolBroker(ToolPolicy(mapOf(CodeRunTool.NAME to Decision.ALLOW)), object : ToolExecutor {
        override fun definitions() = listOf(ToolDefinition(CodeRunTool.NAME, CodeRunTool.NAME, true, "Fixture"))
        override fun execute(tool: String, arguments: Map<String, String>, cancelled: () -> Boolean): ToolExecution {
            executed++
            return execution(arguments, cancelled)
        }
    }, fixture.keys::active)
    try {
        ConversationDriver(fixture.jobs, broker, { change -> change(run) }, { true }).run(run)
    } finally { broker.close() }
    return executed
}

/** A run as the gateway builds it: the offered tools are the run's schemas, and the request itself carries none. */
internal fun scheduledRun(fixture: ConversationFixture, messages: List<ChatMessage>, project: String?, maximumCalls: Int = 6): ConversationRun =
    ConversationRun(fixture.first, GenerationRequest(messages, "fixture", GenerationParameters(512, 0.0, approvalMode = "auto_allowed")),
        listOf(CodeRunTool.schema()), 10, 5000, project = project, maximumCalls = maximumCalls)
