package nodellm.gateway

import com.google.gson.JsonParser
import nodellm.core.*

private fun codeCall(n: Int) = "<function name=\"code.run\"><param name=\"language\">javascript</param><param name=\"code\">print($n)</param></function>"

/** only executed calls use the call budget; identical Work runs without a file change are answered, not run again;
 *  a streak of calls that run nothing closes the tools. Scripted by turn number, with the tools offered on that turn. */
fun main() {
    val master = Identity("master", "native", Role.MASTER, Scopes.user)
    val keys = KeyRegistry(); val firstKey = keys.issue(master, Channel.NATIVE, "first", Scopes.user); val first = keys.authenticate(firstKey.secret)!!
    val workspace = UserWorkspace()
    var executions = 0
    val broker = ToolBroker(ToolPolicy(mapOf("code.run" to Decision.ALLOW, ProjectWriteTool.READ to Decision.ALLOW)), object : ToolExecutor {
        override fun definitions() = listOf(ToolDefinition("code.run", "JS", true, ""))
        override fun execute(tool: String, arguments: Map<String, String>, cancelled: () -> Boolean): ToolExecution {
            executions++; return ToolExecution("printed ${arguments["code"]}")
        }
    }, keys::active, projects = workspace)
    var script: (Int, Boolean) -> String = { _, _ -> "Done" }
    var turn = 0
    val jobs = JobEngine(PriorityScheduler(QueuePolicy()), object : InferenceBackend {
        override val models = listOf(ModelCapabilities("fixture", true, tools = true, toolProtocol = ToolProtocols.MINICPM_XML))
        override fun generate(model: String, messages: List<ChatMessage>, parameters: GenerationParameters,
                              cancelled: () -> Boolean, onText: (String) -> Unit): GenerationOutcome {
            turn++
            onText(script(turn, parameters.tools.isNotEmpty())); return GenerationOutcome(FinishReason.STOP, 20, 10)
        }
        override fun close() = Unit
    }, keys::active)
    val conversations = ConversationEngine(jobs, broker, keys::active, ConversationStore(), 5000)
    val gateway = Gateway(keys, jobs, workspace = workspace, tools = broker, conversations = conversations, limiter = RequestRateLimiter.unlimited())
    val project = JsonParser.parseString(gateway.dispatch("POST", "/api/projects", "Bearer ${firstKey.secret}", "application/json",
        "{\"title\":\"Scratch\"}".toByteArray()).body).asJsonObject["id"].asString
    fun run(scripted: (Int, Boolean) -> String): Map<*, *> {
        executions = 0; turn = 0; script = scripted
        val request = GenerationRequest(listOf(ChatMessage("user", "Run the code three times")), "fixture", GenerationParameters(4096, 0.0, approvalMode = "auto_allowed"))
        val id = conversations.submit(first, request, listOf("code.run", ProjectWriteTool.READ), project = project,
            steps = ConversationGuards.MAXIMUM_STEPS, calls = ConversationGuards.MAXIMUM_CALLS)["id"] as String
        awaitConversationCheck { (conversations.result(first, id) as Map<*, *>)["state"] in ConversationRun.terminalStates }
        return conversations.result(first, id) as Map<*, *>
    }
    try {
        // An identical run with no file change in between is answered with the earlier result and not executed again.
        val repeated = run { n, _ -> when (n) { 1 -> codeCall(1); 2 -> codeCall(1); else -> "Done" } }
        check(repeated["state"] == "COMPLETED" && executions == 1) { "identical run executed $executions times: $repeated" }
        val answers = (repeated["transcript"] as List<*>).filterIsInstance<ChatMessage>().filter { it.role == "tool" }.map { it.content }
        check(answers.any { it.contains("No files changed since the last identical run; the result is the same: printed print(1)") }) { "$answers" }

        // Ten executed calls, each followed by an identical refused copy in the same turn: the budget counts the ten only.
        val budget = run { n, tools -> if (!tools) "Done" else if (n <= 10) codeCall(n) + "\n" + codeCall(n) else "Done" }
        check(budget["state"] == "COMPLETED" && executions == 10 && budget["calls"] == 10) {
            "refused calls must not use the budget: ${budget["state"]} executions=$executions calls=${budget["calls"]} error=${budget["error"]}" }

        // Identical calls that run nothing: after the idle limit the tools close and the next step answers.
        val idle = run { _, tools -> if (tools) codeCall(1) else "Done" }
        check(idle["state"] == "COMPLETED" && executions == 1 && idle["output"] == "Done") {
            "a no-progress streak must close the tools: ${idle["state"]} executions=$executions output=${idle["output"]}" }
        check(idle["calls"] == 1) { "only the executed call counts: ${idle["calls"]}" }
    } finally { broker.close(); jobs.close() }
    println("ConversationNoProgressChecks passed")
}
