package nodellm.gateway

import com.google.gson.JsonParser
import nodellm.core.*

/**
 * phone run (Work, Qwen3.5-2B): project.list_files was called with no arguments at the start of each run and refused as an
 * unknown tool name, because the client's Work list did not offer it. A Work run offers it even when the client list omits it, a
 * zero-argument call runs with the server-bound project, and a chat without a project does not offer it. Both tool formats are checked.
 */
fun main() {
    scenario(ToolProtocols.QWEN_XML, "<tool_call>\n<function=${ProjectListTool.NAME}>\n</function>\n</tool_call>")
    scenario(ToolProtocols.MINICPM_XML, "<function name=\"${ProjectListTool.NAME}\"></function>")
    println("Work list-files checks passed: Work offers project.list_files without a client toggle, a zero-argument call lists the bound project in both tool formats, chat does not")
}

private fun scenario(protocol: String, listingCall: String) {
    val master = Identity("master", "native", Role.MASTER, Scopes.user)
    val keys = KeyRegistry(); val firstKey = keys.issue(master, Channel.NATIVE, "first", Scopes.user); val first = keys.authenticate(firstKey.secret)!!
    val workspace = UserWorkspace()
    val policy = ToolPolicy(mapOf(ProjectListTool.NAME to Decision.ALLOW))
    val broker = ToolBroker(policy, object : ToolExecutor {
        override fun definitions() = emptyList<ToolDefinition>()
        override fun execute(tool: String, arguments: Map<String, String>, cancelled: () -> Boolean) = error("No platform tool expected")
    }, keys::active, projects = workspace, nodeTools = listOf(ProjectListTool(workspace)))
    val offered = mutableListOf<List<String>>()
    val toolResults = mutableListOf<String>()
    val jobs = JobEngine(PriorityScheduler(QueuePolicy()), object : InferenceBackend {
        override val models = listOf(ModelCapabilities("fixture", true, tools = true, toolProtocol = protocol))
        override fun generate(model: String, messages: List<ChatMessage>, parameters: GenerationParameters,
                              cancelled: () -> Boolean, onText: (String) -> Unit): GenerationOutcome {
            offered += parameters.tools.map { it.name }
            val last = messages.last()
            // The model calls the listing with no arguments, as the phone model did, then answers from the result.
            if (last.role == "tool") { toolResults += last.content; onText("Two files.") } else onText(listingCall)
            return GenerationOutcome(FinishReason.STOP, 20, 10)
        }
        override fun close() = Unit
    }, keys::active)
    val conversations = ConversationEngine(jobs, broker, keys::active, ConversationStore(), 5000)
    val gateway = Gateway(keys, jobs, workspace = workspace, tools = broker, conversations = conversations, limiter = RequestRateLimiter.unlimited())
    fun call(method: String, path: String, body: String = "") = gateway.dispatch(method, path, "Bearer ${firstKey.secret}", "application/json", body.toByteArray())
    try {
        val project = JsonParser.parseString(call("POST", "/api/projects", """{"title":"Notes"}""").body).asJsonObject["id"].asString
        check(call("POST", "/api/projects/$project/files/write", """{"path":"docs/a.md","content":"x","expectedVersion":0}""").status == 200)
        check(call("POST", "/api/projects/$project/files/write", """{"path":"src/main.py","content":"print(1)","expectedVersion":0}""").status == 200)

        // A client list without project.list_files (the old Work list): the server still offers it in the project conversation.
        val reply = call("POST", "/api/conversations/runs",
            """{"messages":[{"role":"user","content":"Quali file ci sono?"}],"tools":[],"project":"$project"}""")
        check(reply.status == 202) { "Work run accepted: ${reply.status} ${reply.body}" }
        val id = JsonParser.parseString(reply.body).asJsonObject["id"].asString
        awaitConversationCheck { (conversations.result(first, id) as Map<*, *>?)?.get("state") in ConversationRun.terminalStates }
        val state = (conversations.result(first, id) as Map<*, *>)["state"]
        check(state == "COMPLETED") { "$protocol: zero-argument listing completes: $state" }
        check(offered.first().contains(ProjectListTool.NAME)) { "$protocol: Work run offers project.list_files: ${offered.first()}" }
        val result = toolResults.singleOrNull().orEmpty()
        check(result.contains("Files 1-2 of 2") && result.contains("docs/a.md") && result.contains("src/main.py")) { "$protocol: bound project listed: $result" }
        check("Unknown tool" !in result && "not available" !in result) { "$protocol: $result" }

        // without a project the listing is dropped from the request, not refused; the model never receives it.
        val chat = call("POST", "/api/conversations/runs", """{"messages":[{"role":"user","content":"hi"}],"tools":["${ProjectListTool.NAME}"]}""")
        check(chat.status == 202) { "chat accepted without the project listing: ${chat.status}" }
        val chatId = JsonParser.parseString(chat.body).asJsonObject["id"].asString
        awaitConversationCheck { (conversations.result(first, chatId) as Map<*, *>?)?.get("state") in ConversationRun.terminalStates }
        check(!offered.last().contains(ProjectListTool.NAME)) { "chat does not offer project.list_files: ${offered.last()}" }
    } finally { conversations.close(); broker.close(); jobs.close() }
}
