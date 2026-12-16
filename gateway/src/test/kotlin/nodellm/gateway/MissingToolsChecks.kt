package nodellm.gateway

import com.google.gson.Gson
import com.google.gson.JsonParser
import nodellm.core.Decision
import nodellm.core.Identity
import nodellm.core.InferenceBackend
import nodellm.core.KeyRegistry
import nodellm.core.ModelCapabilities
import nodellm.core.PriorityScheduler
import nodellm.core.QueuePolicy
import nodellm.core.Role
import nodellm.core.Scopes
import nodellm.core.ToolPolicy
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID

/** Previously stubbed tools: image search execution, skills.run activation, MCP resources/prompts, stemmed knowledge recall. */
fun main() {
    val master = Identity("master", "native", Role.MASTER, Scopes.user)
    var fetchedUrl = ""
    val images = WebImageSearchTool(FakePublicFetch { url ->
        fetchedUrl = url
        okPage("""{"results":[
          {"title":"Cat","foreign_landing_url":"https://example.org/cat","url":"https://example.org/cat.jpg","thumbnail":"https://example.org/cat-small.jpg","license":"by","creator":"Ann"},
          {"title":"Bad","foreign_landing_url":"http://example.org/bad","url":"https://example.org/bad.jpg","thumbnail":"https://example.org/bad.jpg"},
          {"title":"NoUrl","foreign_landing_url":"https://example.org/nope"}
        ]}""")
    })
    val imageResult = images.execute(master, mapOf("query" to "red cat", "count" to "2"), { false })
    check("api.openverse.org" in fetchedUrl && "page_size=2" in fetchedUrl) { fetchedUrl }
    check(imageResult.output.contains("[Cat](https://example.org/cat)") && imageResult.sources.single()["url"] == "https://example.org/cat") { imageResult.output }
    check(runCatching { images.validate(mapOf("query" to " ", "count" to "99")) }.isFailure)

    val root = Files.createTempDirectory("missing-tools").toFile()
    try {
        val learned = ModelSkills(File(root, "learned"))
        learned.save(ModelSkills.Entry("budget-notes", "Budget notes.", "Step 1: list incomes.", 1, "master"), emptySet())
        val executor = object : ToolExecutor {
            override fun definitions() = emptyList<ToolDefinition>()
            override fun execute(tool: String, arguments: Map<String, String>, cancelled: () -> Boolean) = error("platform tool not expected")
        }
        val policy = ToolPolicy(mapOf(BuiltinSkills.NAME to Decision.ALLOW, BuiltinSkills.RUN to Decision.ALLOW, ChartTool.NAME to Decision.ALLOW, WebImageSearchTool.NAME to Decision.ALLOW))
        ToolBroker(policy, executor, { true }, skills = BuiltinSkills(learned) { null }, nodeTools = listOf(ChartTool, WebImageSearchTool(FakePublicFetch { okPage(imagesFetch(it)) }))).use { broker ->
            val run = broker.submit(master, BuiltinSkills.RUN, mapOf("name" to "budget-notes", "task" to "make a budget"))
            awaitConversationCheck { broker.result(master, run["id"] as String)?.get("state") == "COMPLETED" }
            val result = broker.result(master, run["id"] as String)!!["result"] as ToolExecution
            check(result.output.startsWith("Active skill budget-notes") && "Step 1: list incomes." in result.output) { result.output }
            val routes = McpServerRoutes(broker)
            fun rpc(method: String, params: String = "{}"): com.google.gson.JsonObject {
                val reply = routes.handle(master, "POST", "/mcp", "application/json", """{"jsonrpc":"2.0","id":1,"method":"$method","params":$params}""".toByteArray())!!
                return JsonParser.parseString(reply.body).asJsonObject
            }
            val resources = rpc("resources/list").getAsJsonObject("result").getAsJsonArray("resources").map { it.asJsonObject.get("uri").asString }
            check("node://tools" in resources && "node://capabilities" in resources) { resources.toString() }
            val read = rpc("resources/read", """{"uri":"node://tools"}""").getAsJsonObject("result").getAsJsonArray("contents")[0].asJsonObject.get("text").asString
            check("chart.create" in read && "web.images" in read) { read }
            val prompt = rpc("prompts/get", """{"name":"node-assistant"}""").getAsJsonObject("result").getAsJsonArray("messages")[0].asJsonObject.getAsJsonObject("content").get("text").asString
            check(prompt.startsWith("You are NodeLLM")) { prompt.take(80) }
            check(rpc("resources/read", """{"uri":"node://nope"}""").has("error"))
        }
        val parsedResources = McpClient.parseResources(JsonParser.parseString("""{"resources":[{"uri":"node://x","name":"X"}]}""").asJsonObject)
        check(parsedResources.single().uri == "node://x")
        check(McpClient.parsePrompts(JsonParser.parseString("""{"prompts":[{"name":"p1","description":"d"}]}""").asJsonObject).single().name == "p1")

        val library = File(root, "knowledge"); val user = "alice"
        val sha = MessageDigest.getInstance("SHA-256").digest(user.toByteArray()).joinToString("") { "%02x".format(it) }
        val dir = File(library, sha).apply { mkdirs() }; val id = UUID.randomUUID().toString()
        File(dir, "$id.txt").writeText("The studies document costs 850.")
        File(dir, "index.json").writeText(Gson().toJson(listOf(KnowledgeBase.Document(id, "notes.txt", 30, 1))))
        check(KnowledgeBase(library, null).search(user, "study document").single().text.contains("850")) { "stemmed recall failed" }
    } finally { root.deleteRecursively() }
    val keys = KeyRegistry(); var harnessSeen = ""; var compactionSeen: Boolean? = null
    val control = object : NodeControl {
        override fun snapshot(): Map<String, Any?> = emptyMap()
        override fun configureEngine(contextSize: Int, threads: Int) {}
        override fun setSystemPrompt(prompt: String) {}
        override fun setPort(port: Int) {}
        override fun setSearchKey(secret: String) {}
        override fun pickModel() {}
        override fun reloadModel() {}
        override fun setHarnessPrompt(prompt: String) { harnessSeen = prompt }
        override fun setCompaction(enabled: Boolean) { compactionSeen = enabled }
    }
    val backend = object : InferenceBackend {
        override val models = emptyList<ModelCapabilities>()
        override fun generate(model: String, messages: List<nodellm.core.ChatMessage>, parameters: nodellm.core.GenerationParameters, cancelled: () -> Boolean, onText: (String) -> Unit): nodellm.core.GenerationOutcome = error("unused")
        override fun close() = Unit
    }
    JobEngine(PriorityScheduler(QueuePolicy()), backend, keys::active).use { engine ->
        val admin = AdminRoutes(keys, engine, QueuePolicy(), ToolPolicy(), control)
        val saved = admin.handle(master, "PUT", "/api/admin/harness-prompt", "application/json", """{"prompt":"Master harness"}""".toByteArray())
        check(saved.status == 200 && harnessSeen == "Master harness") { saved.body }
        check(admin.handle(master, "PUT", "/api/admin/harness-prompt", "application/json", """{"prompt":"  "}""".toByteArray()).status == 400)
        val compacted = admin.handle(master, "PUT", "/api/admin/compaction", "application/json", """{"enabled":true}""".toByteArray())
        check(compacted.status == 200 && compactionSeen == true) { compacted.body }
        check(admin.handle(master, "PUT", "/api/admin/compaction", "application/json", """{"enabled":"yes"}""".toByteArray()).status == 400)
    }
    println("Missing-tool checks passed: web.images execution, skills.run activation, MCP resources/prompts, stemmed knowledge recall, master harness/compaction settings")
}

private fun imagesFetch(url: String): String = """{"results":[]}"""
