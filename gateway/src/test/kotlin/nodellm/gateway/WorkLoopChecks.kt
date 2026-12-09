package nodellm.gateway

import com.google.gson.JsonParser
import nodellm.core.*

/** Work runs: full step/call budget, identical failures stop, deleted projects stop their runs, chat budgets unchanged. */
fun main() {
    val master = Identity("master", "native", Role.MASTER, Scopes.user)
    val keys = KeyRegistry(); val firstKey = keys.issue(master, Channel.NATIVE, "first", Scopes.user); val first = keys.authenticate(firstKey.secret)!!
    val workspace = UserWorkspace()
    val policy = ToolPolicy(mapOf(ProjectWriteTool.NAME to Decision.ALLOW, ProjectWriteTool.READ to Decision.ALLOW))
    val broker = ToolBroker(policy, object : ToolExecutor {
        override fun definitions() = emptyList<ToolDefinition>()
        override fun execute(tool: String, arguments: Map<String, String>, cancelled: () -> Boolean) = error("No platform tool expected")
    }, keys::active, projects = workspace)
    var turns = 0
    val jobs = JobEngine(PriorityScheduler(QueuePolicy()), object : InferenceBackend {
        override val models = listOf(ModelCapabilities("fixture", true, tools = true, toolProtocol = ToolProtocols.MINICPM_XML))
        override fun generate(model: String, messages: List<ChatMessage>, parameters: GenerationParameters,
                              cancelled: () -> Boolean, onText: (String) -> Unit): GenerationOutcome {
            turns++
            // The first turn writes the file; every later turn reads the same file again, so no step is a failure.
            onText(if (turns == 1) "<function name=\"project.write_file\"><param name=\"path\">docs/a.md</param><param name=\"content\">x</param></function>"
                else "<function name=\"project.read_file\"><param name=\"path\">docs/a.md</param></function>")
            return GenerationOutcome(FinishReason.STOP, 20, 10)
        }
        override fun close() = Unit
    }, keys::active)
    val conversations = ConversationEngine(jobs, broker, keys::active, ConversationStore(), 5000)
    val gateway = Gateway(keys, jobs, workspace = workspace, tools = broker, conversations = conversations, limiter = RequestRateLimiter.unlimited())
    fun state(id: String) = conversations.result(first, id) as Map<*, *>
    // Profiles ask before writes by default; the master approves each request on the phone, as in ProjectWriteChecks.
    fun finished(id: String): Map<*, *> { awaitConversationCheck { broker.pending(master, Channel.NATIVE).forEach { broker.approve(master, Channel.NATIVE, it["id"] as String, true) }; state(id)["state"] in ConversationRun.terminalStates }; return state(id) }
    fun request() = GenerationRequest(listOf(ChatMessage("user", "Fix docs/a.md")), "fixture", GenerationParameters(4096, 0.0, approvalMode = "auto_allowed"))
    try {
        val created = gateway.dispatch("POST", "/api/projects", "Bearer ${firstKey.secret}", "application/json", "{\"title\":\"Docs\"}".toByteArray())
        val project = JsonParser.parseString(created.body).asJsonObject["id"].asString
        val names = listOf(ProjectWriteTool.NAME, ProjectWriteTool.READ)

        // Through the public route, so the budget is the one a client gets: 24 steps and 20 tool calls for a Work run.
        val body = "{\"messages\":[{\"role\":\"user\",\"content\":\"Fix docs/a.md\"}],\"parameters\":{\"maximumTokens\":4096}," +
            "\"tools\":[\"project.write_file\",\"project.read_file\"],\"project\":\"$project\"}"
        val reply = gateway.dispatch("POST", "/api/conversations/runs", "Bearer ${firstKey.secret}", "application/json", body.toByteArray())
        check(reply.status == 202) { "${reply.status} ${reply.body}" }
        val work = JsonParser.parseString(reply.body).asJsonObject
        check(work["maximumSteps"].asInt == 24) { "Work runs get the full step budget" }
        val stopped = finished(work["id"].asString)
        // A closed step that still asks for calls answers from the run's results: the run completes and says why no tool ran.
        check(stopped["state"] == "COMPLETED" && stopped["calls"] == 20) { "20 calls then a clear stop: ${stopped["state"]} ${stopped["calls"]} ${stopped["error"]} ${created.body}" }
        check((stopped["output"] as String).contains("20-tool-call limit")) { stopped["output"].toString() }
        check((stopped["steps"] as Int) <= 24)

        // Chat keeps its budget: 8 steps by default.
        val chat = conversations.submit(first, request(), emptyList())
        check(chat["maximumSteps"] == 8) { "chat keeps the default step budget" }

        // A deleted project stops its run with an actionable message instead of a generic failure.
        conversations.projectAlive = { _, _ -> false }
        val deleted = finished(conversations.submit(first, request(), names, project = "ghost")["id"] as String)
        check(deleted["state"] == "CANCELLED" && deleted["error"] == ConversationGuards.PROJECT_REMOVED) { "${deleted["state"]} ${deleted["error"]}" }
        conversations.projectAlive = { _, _ -> true }
    } finally { conversations.close(); broker.close(); jobs.close() }

    // Repeated-call rules: chat refuses an identical call once; Work repeats it; two identical failures in a row stop a run.
    val request = GenerationRequest(listOf(ChatMessage("user", "x")), null, GenerationParameters(16))
    val chat = ConversationRun(first, request, emptyList(), 8, 5000)
    val work = ConversationRun(first, request, emptyList(), 24, 5000, project = "p", maximumCalls = 20)
    check(!ConversationGuards.refuses(chat, "a") && ConversationGuards.refuses(chat, "a")) { "chat refuses the repeat" }
    check(!ConversationGuards.refuses(work, "a") && !ConversationGuards.refuses(work, "a")) { "Work repeats an identical call" }
    check(ConversationGuards.failureStreak(work, "a", true) == 1 && ConversationGuards.failureStreak(work, "a", true) == ConversationGuards.FAILURE_STREAK_LIMIT)
    check(ConversationGuards.failureStreak(work, "a", true) == 3 && ConversationGuards.failureStreak(work, "a", false) == 0)
    check(ConversationGuards.failureStreak(work, "a", true) == 1) { "a success resets the streak" }
    check(ConversationGuards.failureStreak(work, "b", true) == 1 && ConversationGuards.failureStreak(work, "a", true) == 1) { "another call in between resets the streak" }
    val closeAt = RepeatedResults.CLOSE_AT
    check(!ConversationGuards.closesTools(work, closeAt, failed = false) && ConversationGuards.closesTools(work, closeAt, failed = true)) { "unchanged successful reads do not close tools in Work" }
    check(!ConversationGuards.closesTools(chat, 2, failed = false) && ConversationGuards.closesTools(chat, closeAt, failed = false)) { "chat closes tools on the second labelled repeat" }
    check(ConversationGuards.MAXIMUM_STEPS == 24 && ConversationGuards.MAXIMUM_CALLS == 20 && ConversationGuards.DEFAULT_CALLS == 6)
    println("Work loop checks passed: Work runs get 24 steps and 20 calls, chat keeps 8/6, identical failures stop with a message, repeated successful reads continue, deleted projects stop their run")
}
