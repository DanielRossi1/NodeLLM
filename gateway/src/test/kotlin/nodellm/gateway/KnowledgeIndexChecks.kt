package nodellm.gateway

import com.google.gson.Gson
import com.google.gson.JsonParser
import nodellm.core.*
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID

/** Regression: a damaged document library index made every conversation of its owner fail with CONVERSATION_UNAVAILABLE.
 *  The library now fails closed alone (typed 503, bytes untouched) and the chat keeps working without knowledge.search. */
fun main() {
    val root = Files.createTempDirectory("knowledge-index").toFile()
    fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    fun folder(base: File, user: String) = base.resolve(sha(user.toByteArray())).apply { mkdirs() }
    fun snapshot(dir: File) = dir.listFiles()!!.sortedBy { it.name }.associate { it.name to sha(it.readBytes()) }
    var checks = 0
    try {
        val library = File(root, "unit"); val dir = folder(library, "alice")
        val id = UUID.randomUUID().toString(); File(dir, "$id.txt").writeText("Il canone mensile è di 850 euro.")
        fun entry(fields: String) = """[{$fields}]"""
        val valid = """"id":"$id","name":"contratto.txt","characters":32,"addedAt":1"""
        val damaged = listOf("{", "null", "[null]", "{}", "[]x", entry(""""id":"$id","name":"a","characters":1"""),
            entry("$valid,\"extra\":1"), entry(valid.replace(id, "1")), entry(valid.replace("contratto.txt", "n".repeat(129))),
            entry(valid.replace("\"characters\":32", "\"characters\":-1")), entry(valid.replace("\"characters\":32", "\"characters\":1.5")),
            entry(valid.replace("\"addedAt\":1", "\"addedAt\":\"1\"")), "[{$valid},{$valid}]",
            (1..51).joinToString(",", "[", "]") { """{"id":"${UUID.randomUUID()}","name":"d","characters":1,"addedAt":1}""" })
        val bodies = damaged.map { it.toByteArray() } + listOf(byteArrayOf(0x5b, 0xff.toByte(), 0x5d), ByteArray(65_537) { 0x20 })
        for (bytes in bodies) {
            File(dir, "index.json").writeBytes(bytes); val before = snapshot(dir)
            val base = KnowledgeBase(library, null)
            check(runCatching { base.list("alice") }.exceptionOrNull() is KnowledgeIndexInvalid) { "rejected: ${String(bytes).take(60)}" }
            check(runCatching { base.remove("alice", id) }.exceptionOrNull() is KnowledgeIndexInvalid)
            check(runCatching { base.search("alice", "canone") }.exceptionOrNull() is KnowledgeIndexInvalid)
            val reply = KnowledgeRoutes(base).handle(Identity("alice", "fixture", Role.USER, Scopes.user), "GET", "/api/knowledge", byteArrayOf())!!
            check(reply.status == 503 && "KNOWLEDGE_UNAVAILABLE" in reply.body && "preserved" in reply.body) { reply.body }
            val deleted = KnowledgeRoutes(base).handle(Identity("alice", "fixture", Role.USER, Scopes.user), "DELETE", "/api/knowledge/$id", byteArrayOf())!!
            check(deleted.status == 503 && "KNOWLEDGE_UNAVAILABLE" in deleted.body) { deleted.body }
            check(snapshot(dir) == before) { "a damaged index and its copies are never rewritten or deleted" }
            checks += 6
        }
        // The format written by the previous release (Gson of Document) stays readable.
        File(dir, "index.json").writeText(Gson().toJson(listOf(KnowledgeBase.Document(id, "contratto.txt", 32, 1))))
        check(KnowledgeBase(library, null).list("alice").single().id == id); checks++
        check(KnowledgeBase(library, null).search("alice", "canone").single().text.contains("850")); checks++

        // Route: the owner's chat still runs, and knowledge.search is not offered while the index is unreadable.
        val master = Identity("master", "native", Role.MASTER, Scopes.user)
        val keys = KeyRegistry(); val key = keys.issue(master, Channel.NATIVE, "user", Scopes.user); val user = keys.authenticate(key.secret)!!
        val shared = File(root, "route"); val knowledge = KnowledgeBase(shared, null)
        File(folder(shared, user.userId), "index.json").writeText("{")
        val offered = mutableListOf<List<String>>()
        val policy = ToolPolicy(mapOf("code.run" to Decision.ALLOW, KnowledgeSearchTool.NAME to Decision.ALLOW))
        val broker = ToolBroker(policy, object : ToolExecutor {
            override fun definitions() = listOf(ToolDefinition("code.run", "JS", true, ""))
            override fun execute(tool: String, arguments: Map<String, String>, cancelled: () -> Boolean) = ToolExecution("42")
        }, keys::active, nodeTools = listOf(KnowledgeSearchTool(knowledge)))
        val jobs = JobEngine(PriorityScheduler(QueuePolicy()), object : InferenceBackend {
            override val models = listOf(ModelCapabilities("fixture", true, tools = true, toolProtocol = ToolProtocols.MINICPM_XML))
            override fun generate(model: String, messages: List<ChatMessage>, parameters: GenerationParameters, cancelled: () -> Boolean, onText: (String) -> Unit): GenerationOutcome {
                offered += parameters.tools.map { it.name }; onText("ok"); return GenerationOutcome(FinishReason.STOP, 5, 2)
            }
            override fun close() = Unit
        }, keys::active)
        val conversations = ConversationEngine(jobs, broker, keys::active, ConversationStore(), 5000)
        val gateway = Gateway(keys, jobs, workspace = UserWorkspace(), tools = broker, conversations = conversations, knowledge = knowledge, limiter = RequestRateLimiter.unlimited())
        try {
            for (tools in listOf("[]", """["code.run"]""", """["${KnowledgeSearchTool.NAME}"]""")) {
                val reply = gateway.dispatch("POST", "/api/conversations/runs", "Bearer ${key.secret}", "application/json",
                    """{"messages":[{"role":"user","content":"hello"}],"tools":$tools}""".toByteArray())
                check(reply.status == 202) { "the chat keeps working with a damaged library: ${reply.status} ${reply.body}" }
                val run = JsonParser.parseString(reply.body).asJsonObject["id"].asString
                awaitConversationCheck { (conversations.result(user, run) as Map<*, *>)["state"] in ConversationRun.terminalStates }
                check((conversations.result(user, run) as Map<*, *>)["state"] == "COMPLETED")
                check(KnowledgeSearchTool.NAME !in offered.last()) { "an unreadable library is never offered: ${offered.last()}" }
                checks += 3
            }
        } finally { conversations.close(); broker.close(); jobs.close() }
    } finally { root.deleteRecursively() }
    println("Knowledge index checks passed: $checks checks, 16 damaged indexes fail closed with bytes kept, legacy format read, chat unaffected")
}
