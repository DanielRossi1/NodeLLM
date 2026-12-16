package nodellm.gateway

import com.google.gson.JsonParser
import java.io.File
import java.time.ZoneId
import java.time.ZonedDateTime
import nodellm.android.PrefixSignatureFiles
import nodellm.core.*

/**
 * Regression: the warm-up replayed a Work signature (project and code tools) for a plain chat
 * turn, so only 637 of 1380 prompt tokens were reused. The system text of every warm-up must equal the system text of the
 * real default chat turn, byte for byte, after a fresh install, after a chat turn, and after a Work turn.
 */
fun main() {
    val now = ZonedDateTime.of(2026, 11, 24, 9, 0, 0, 0, ZoneId.of("Europe/Rome"))
    val master = Identity("master", "native", Role.MASTER, Scopes.user)
    val keys = KeyRegistry()
    val authorized: (Identity) -> Boolean = { it.role == Role.MASTER || keys.active(it) }
    val workspace = UserWorkspace()
    val learned = ModelSkills(null)
    val skills = BuiltinSkills(learned) { name -> when (name) {
        "skills/index.txt" -> "code\nalt"
        "skills/code.md" -> "---\nname: code\ndescription: Packaged coding guide.\n---\nbody"
        "skills/alt.md" -> "---\nname: alt\ndescription: Packaged alternative guide.\n---\nbody"
        else -> null } }
    // "alt" is off by default for this user: the real turn and the warm-up must both leave it out of the index.
    val routes = SkillRoutes(skills, learned, SkillOverrides(OwnedRecords(null, "skill copies", SkillOverrides.LIMITS)),
        ChatSkillStore(OwnedRecords(null, "chat selections", ChatSkillStore.LIMITS)), { _, _ -> true }, { setOf("alt") })
    val policy = ToolPolicy(mapOf(BuiltinSkills.NAME to Decision.ALLOW, ModelSkills.CREATE to Decision.ASK, UserQuestion.NAME to Decision.ALLOW, MathTool.NAME to Decision.ALLOW))
    val broker = ToolBroker(policy, object : ToolExecutor {
        override fun definitions() = emptyList<ToolDefinition>()
        override fun execute(tool: String, arguments: Map<String, String>, cancelled: () -> Boolean) = ToolExecution("")
    }, authorized, skills = skills, nodeTools = listOf(learned.CreateTool({ emptySet() }), MathTool))
    val captured = mutableListOf<Pair<List<ChatMessage>, GenerationParameters>>()
    val model = ModelCapabilities("fixture", true, tools = true, toolProtocol = ToolProtocols.MINICPM_XML)
    val jobs = JobEngine(PriorityScheduler(QueuePolicy()), object : InferenceBackend {
        override val models = listOf(model)
        override fun generate(model: String, messages: List<ChatMessage>, parameters: GenerationParameters, cancelled: () -> Boolean, onText: (String) -> Unit): GenerationOutcome {
            captured += messages to parameters; onText("ok"); return GenerationOutcome(FinishReason.STOP, 5, 2)
        }
        override fun close() = Unit
    }, authorized)
    val conversations = ConversationEngine(jobs, broker, authorized, ConversationStore(), 5000)
    val gateway = Gateway(keys, jobs, workspace = workspace, tools = broker, conversations = conversations, skills = routes, skillContext = { id, selected -> routes.index(id, selected) }, limiter = RequestRateLimiter.unlimited())
    workspace.updateProfile(master.userId, JsonParser.parseString("""{"thinkingEffort":"auto","instructions":"Be brief."}""").asJsonObject)
    /** The real turn through the route, orchestrator and parameter preparation; [tools] is the composer's request. */
    fun realTurn(tools: String): Pair<List<ChatMessage>, GenerationParameters> {
        val body = """{"messages":[{"role":"user","content":"Ciao"}],"tools":[$tools],"parameters":{"thinkingEffort":"auto","rollingContext":true}}"""
        val response = gateway.nativeDispatch(master, "POST", "/api/conversations/runs", "application/json", body.toByteArray())
        check(response.status == 202) { "run accepted: ${response.body}" }
        val id = JsonParser.parseString(response.body).asJsonObject["id"].asString
        awaitConversationCheck { (conversations.result(master, id) as Map<*, *>)["state"] in ConversationRun.terminalStates }
        return captured.last()
    }
    /** The system prefix a request renders: the system bytes and the tool schema JSON that the template places in the same message. */
    fun system(parameters: GenerationParameters, messages: List<ChatMessage>): String = NativePrompt("SYSTEM", parameters, now = now, turnMessages = messages).let { prompt ->
        String(prompt.encode(messages).second[0], Charsets.UTF_8) + "\u0000" + String(prompt.tools, Charsets.UTF_8) }
    val root = File("build/prefix-warmup/equality").apply { deleteRecursively(); mkdirs() }
    val tag = PrefixCacheTag.of("MiniCPM5", "1", "2")
    /** What the phone reads at warm-up: the chat signature file of this model, if any. */
    fun savedChat(): PrefixSignature? = PrefixSignatureFiles.chatFile(root, tag)?.let { PrefixSignature.decode(it.readText()) }
    val current = { PrefixSignature.of(PersonalTurn.defaultMaster(workspace, master, { routes.index(it, routes.selection(it, null, usable = true)) }, DefaultChatTools.offered(broker, master, model), ToolProtocols.MINICPM_XML), 0) }
    try {
        val (messages, real) = realTurn("\"skills.read\",\"user.ask\"")
        val expected = system(real, messages)
        check(expected.contains("Be brief.")) { "the real turn renders the master's instructions" }

        // 1. Fresh install: no file, so the synthesized chat signature is replayed.
        val fresh = PrefixWarmupChoice.choose(savedChat(), current())
        check(fresh.second == PrefixWarmupSource.SYNTHESIZED) { "fresh install synthesizes" }
        check(system(fresh.first.warmUpParameters(), listOf(ChatMessage("user", "Warm-up."))) == expected) { "fresh install: warm-up system prefix differs from the real chat" }

        // 2. After a chat turn: the saved chat signature is written, read back from its file and replayed.
        val chatSignature = PrefixSignature.of(real, promptTokens = 1380, rate = PrefixRate(1024, 18_000))
        PrefixSignatureFiles.file(root, tag, PrefixSignature.CHAT).writeText(chatSignature.encode())
        val afterChat = PrefixWarmupChoice.choose(savedChat(), current())
        check(afterChat.second == PrefixWarmupSource.SAVED) { "a matching saved chat signature is replayed" }
        check(system(afterChat.first.warmUpParameters(), listOf(ChatMessage("user", "Warm-up."))) == expected) { "after a chat turn: warm-up system prefix differs from the real chat" }

        // 3. After a Work turn, first with no chat signature on disk (the state), then with both files present.
        val work = real.copy(tools = real.tools + ModelTool("code.run", "Run code.", "code", "Code."))
        val workKind = PrefixSignature.kindOf(work.tools)
        check(workKind.startsWith("tools-")) { "a Work tool set has its own kind" }
        val workSignature = PrefixSignature.of(work, 2632, PrefixRate(1024, 835))
        PrefixSignatureFiles.chatFile(root, tag)?.delete()
        PrefixSignatureFiles.file(root, tag, workKind).writeText(workSignature.encode())
        check(system(workSignature.warmUpParameters(), listOf(ChatMessage("user", "Warm-up."))) != expected) { "the Work prefix really differs (the bug)" }
        check(PrefixWarmupChoice.choose(savedChat(), current()).second == PrefixWarmupSource.SYNTHESIZED) { "Work only: no chat signature to replay" }
        val afterWork = PrefixWarmupChoice.choose(savedChat(), current()).first
        check(system(afterWork.warmUpParameters(), listOf(ChatMessage("user", "Warm-up."))) == expected) { "after a Work turn (no chat file): warm-up system prefix differs from the real chat" }
        PrefixSignatureFiles.file(root, tag, PrefixSignature.CHAT).writeText(chatSignature.encode())
        val afterWorkWithChat = PrefixWarmupChoice.choose(savedChat(), current()).first
        check(system(afterWorkWithChat.warmUpParameters(), listOf(ChatMessage("user", "Warm-up."))) == expected) { "after a Work turn (chat file present): warm-up system prefix differs from the real chat" }
        check(PrefixWarmupChoice.choose(workSignature, current()).second == PrefixWarmupSource.SYNTHESIZED) { "a Work signature is never replayed for chat" }

        // 4. A stale saved chat signature (instructions changed since its turn) is not replayed.
        val stale = PrefixSignature.of(real.copy(personalInstructions = "Old instructions."), 1380, PrefixRate(1024, 18_000))
        check(PrefixWarmupChoice.choose(stale, current()).second == PrefixWarmupSource.SYNTHESIZED) { "a stale signature is not replayed" }
        check(system(PrefixWarmupChoice.choose(stale, current()).first.warmUpParameters(), listOf(ChatMessage("user", "Warm-up."))) == expected) { "stale: warm-up system prefix differs from the real chat" }
    } finally { conversations.close(); broker.close(); jobs.close(); root.deleteRecursively() }
    println("Prefix warm-up equality checks passed: the warm-up system prefix equals the real default chat byte for byte after install, a chat turn and a Work turn")
}
