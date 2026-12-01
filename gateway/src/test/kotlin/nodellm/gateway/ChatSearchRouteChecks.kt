package nodellm.gateway

import com.google.gson.JsonParser
import nodellm.core.*

/** Regression (17 October, phone): a new chat offered chat.search and the model called it five times. It is offered only
 *  when the saved chat holds turns that the request does not carry. */
fun main() {
    val master = Identity("master", "native", Role.MASTER, Scopes.user)
    val keys = KeyRegistry(); val key = keys.issue(master, Channel.NATIVE, "user", Scopes.user); val user = keys.authenticate(key.secret)!!
    val workspace = UserWorkspace(); val offered = mutableListOf<List<String>>()
    val policy = ToolPolicy(mapOf("code.run" to Decision.ALLOW, ChatSearchTool.NAME to Decision.ALLOW))
    val broker = ToolBroker(policy, object : ToolExecutor {
        override fun definitions() = listOf(ToolDefinition("code.run", "JS", true, ""))
        override fun execute(tool: String, arguments: Map<String, String>, cancelled: () -> Boolean) = ToolExecution("42")
    }, keys::active, nodeTools = listOf(ChatSearchTool(workspace)))
    val jobs = JobEngine(PriorityScheduler(QueuePolicy()), object : InferenceBackend {
        override val models = listOf(ModelCapabilities("fixture", true, tools = true, toolProtocol = ToolProtocols.MINICPM_XML))
        override fun generate(model: String, messages: List<ChatMessage>, parameters: GenerationParameters, cancelled: () -> Boolean, onText: (String) -> Unit): GenerationOutcome {
            offered += parameters.tools.map { it.name }; onText("ok"); return GenerationOutcome(FinishReason.STOP, 5, 2)
        }
        override fun close() = Unit
    }, keys::active)
    val conversations = ConversationEngine(jobs, broker, keys::active, ConversationStore(), 5000)
    val gateway = Gateway(keys, jobs, workspace = workspace, tools = broker, conversations = conversations, limiter = RequestRateLimiter.unlimited())
    fun call(method: String, path: String, body: String) = gateway.dispatch(method, path, "Bearer ${key.secret}", "application/json", body.toByteArray())
    fun offeredFor(chat: String, messages: Int): List<String> {
        val history = (1..messages).joinToString(",") { """{"role":"${if (it % 2 == 1) "user" else "assistant"}","content":"turn $it"}""" }
        val id = JsonParser.parseString(call("POST", "/api/conversations/runs", """{"messages":[$history],"tools":["code.run"],"chat":"$chat"}""").body).asJsonObject["id"].asString
        awaitConversationCheck { (conversations.result(user, id) as Map<*, *>)["state"] in ConversationRun.terminalStates }
        return offered.last()
    }
    try {
        fun save(count: Int) = JsonParser.parseString(call("POST", "/api/chats", """{"title":"T","messages":[${(1..count).joinToString(",") {
            """{"type":"${if (it % 2 == 1) "user" else "assistant"}","text":"turn $it","complete":true}""" }}]}""").body).asJsonObject["id"].asString
        check(ChatSearchTool.NAME !in offeredFor(save(1), 1)) { "a new chat has nothing to search" }
        check(ChatSearchTool.NAME !in offeredFor(save(5), 5)) { "every saved turn is already in the request" }
        check(ChatSearchTool.NAME !in offeredFor(save(2), 1)) { "the saved answer placeholder of a new chat is not an archived turn" }
        check(ChatSearchTool.NAME in offeredFor(save(30), 5)) { "older turns live only in the archive" }
    } finally { conversations.close(); broker.close(); jobs.close() }
    println("Chat search route checks passed: not offered for new or fully sent chats, offered when older turns are only archived")
}
