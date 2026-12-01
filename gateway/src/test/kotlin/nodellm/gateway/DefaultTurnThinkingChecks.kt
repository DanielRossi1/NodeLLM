package nodellm.gateway

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.time.ZoneId
import java.time.ZonedDateTime
import nodellm.android.NativePrompt
import nodellm.core.*

/**
 * Regression: a new master chat sent "Ciao" with the default effort and reasoned for 120 tokens.
 * The request below is the composer's default body (skills.read and user.ask) through the real route, orchestrator and
 * parameter preparation. The default chat does not offer skills.create (policy ASK), so the greeting must stay SHORT.
 */
fun main() {
    val master = Identity("master", "native", Role.MASTER, Scopes.user)
    val keys = KeyRegistry()
    // The phone master is not a stored key: it is authorized by its native identity alone.
    val authorized: (Identity) -> Boolean = { it.role == Role.MASTER || keys.active(it) }
    val workspace = UserWorkspace()
    val learned = ModelSkills(null)
    val skills = BuiltinSkills(learned) { name -> if (name == "skills/index.txt") "code" else if (name == "skills/code.md") "---\nname: code\ndescription: Packaged coding guide for tests.\n---\nbody" else null }
    // Production defaults (NodeRuntime): skills.read ALLOW, skills.create ASK, user.ask ALLOW.
    val policy = ToolPolicy(mapOf(BuiltinSkills.NAME to Decision.ALLOW, ModelSkills.CREATE to Decision.ASK, UserQuestion.NAME to Decision.ALLOW))
    val broker = ToolBroker(policy, object : ToolExecutor {
        override fun definitions() = emptyList<ToolDefinition>()
        override fun execute(tool: String, arguments: Map<String, String>, cancelled: () -> Boolean) = ToolExecution("")
    }, authorized, skills = skills, nodeTools = listOf(learned.CreateTool({ emptySet() })))
    val captured = mutableListOf<Pair<List<ChatMessage>, GenerationParameters>>()
    val jobs = JobEngine(PriorityScheduler(QueuePolicy()), object : InferenceBackend {
        override val models = listOf(ModelCapabilities("fixture", true, tools = true, toolProtocol = ToolProtocols.MINICPM_XML))
        override fun generate(model: String, messages: List<ChatMessage>, parameters: GenerationParameters, cancelled: () -> Boolean, onText: (String) -> Unit): GenerationOutcome {
            captured += messages to parameters; onText("ok"); return GenerationOutcome(FinishReason.STOP, 5, 2)
        }
        override fun close() = Unit
    }, authorized)
    val conversations = ConversationEngine(jobs, broker, authorized, ConversationStore(), 5000)
    val gateway = Gateway(keys, jobs, workspace = workspace, tools = broker, conversations = conversations, limiter = RequestRateLimiter.unlimited())
    // The composer sends "auto"; the master's stored preference decides the effort, as in a real chat.
    workspace.updateProfile(master.userId, JsonParser.parseString("""{"thinkingEffort":"auto"}""").asJsonObject)
    fun submit(text: String): Pair<List<ChatMessage>, GenerationParameters> {
        val body = """{"messages":[{"role":"user","content":"$text"}],"tools":["skills.read","user.ask"],"parameters":{"thinkingEffort":"auto","rollingContext":true}}"""
        val response = gateway.nativeDispatch(master, "POST", "/api/conversations/runs", "application/json", body.toByteArray())
        check(response.status == 202) { "run accepted: ${response.body}" }
        val id = JsonParser.parseString(response.body).asJsonObject["id"].asString
        awaitConversationCheck { (conversations.result(master, id) as Map<*, *>)["state"] in ConversationRun.terminalStates }
        check(captured.isNotEmpty()) { "no generation: ${conversations.result(master, id)}" }
        return captured.last()
    }
    try {
        for (greeting in listOf("Ciao", "Cia")) {
            val (messages, parameters) = submit(greeting)
            val names = parameters.tools.map { it.name }
            check(ModelSkills.CREATE !in names && "skills.read" in names && "user.ask" in names) { "default chat offers $names" }
            val prompt = NativePrompt("SYSTEM", parameters, protocol = ToolProtocols.MINICPM_XML,
                now = ZonedDateTime.of(2026, 11, 24, 9, 0, 0, 0, ZoneId.of("Europe/Rome")), turnMessages = messages)
            check(!prompt.thinking) { "\"$greeting\" must not reason; effort ${parameters.thinkingEffort}; offered tools were $names" }
        }
        check(ModelSkills.CREATE in submit("Crea una skill per le ricette").second.tools.map { it.name }) { "an explicit request offers skills.create" }
        val (messages, parameters) = submit("Dimostra che √2 è irrazionale")
        check(NativePrompt("SYSTEM", parameters, turnMessages = messages).thinking) { "a hard turn keeps reasoning: effort ${parameters.thinkingEffort} tools ${parameters.tools.map { it.name }} messages $messages" }
    } finally { conversations.close(); broker.close(); jobs.close() }
    println("Default turn thinking checks passed: the composer default chat keeps \"Ciao\" and \"Cia\" without reasoning, hard turns still reason")
}
