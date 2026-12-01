package nodellm.gateway

import com.google.gson.Gson
import com.google.gson.JsonParser
import nodellm.core.*

/** The model writes files only into the caller's own Work project bound by the server, after policy. */
fun main() {
    val master = Identity("master", "native", Role.MASTER, Scopes.user)
    val keys = KeyRegistry(); val firstKey = keys.issue(master, Channel.NATIVE, "first", Scopes.user); val first = keys.authenticate(firstKey.secret)!!
    val otherKey = keys.issue(master, Channel.NATIVE, "second", Scopes.user); val other = keys.authenticate(otherKey.secret)!!
    var answer = "<function name=\"project.write_file\"><param name=\"path\">docs/fourier.md</param><param name=\"content\"><![CDATA[# Fourier\n\$X(f)\$ è 🚀]]></param></function>"
    val contexts = mutableListOf<String>()
    val workspace = UserWorkspace(); val policy = ToolPolicy(mapOf(ProjectWriteTool.NAME to Decision.ALLOW, ProjectWriteTool.READ to Decision.ALLOW))
    val broker = ToolBroker(policy, object : ToolExecutor {
        override fun definitions() = emptyList<ToolDefinition>()
        override fun execute(tool: String, arguments: Map<String, String>, cancelled: () -> Boolean) = error("No platform tool expected")
    }, keys::active, projects = workspace)
    val jobs = JobEngine(PriorityScheduler(QueuePolicy()), object : InferenceBackend {
        override val models = listOf(ModelCapabilities("fixture", true, tools = true, toolProtocol = ToolProtocols.MINICPM_XML))
        override fun generate(model: String, messages: List<ChatMessage>, parameters: GenerationParameters, cancelled: () -> Boolean, onText: (String) -> Unit): GenerationOutcome {
            check(ProjectWriteTool.NAME in parameters.tools.map { it.name } && parameters.tools.first { it.name == ProjectWriteTool.NAME }.arguments.map { it.first } == listOf("path", "content"))
            contexts += listOf(parameters.skillContext, parameters.turnNotes).joinToString("\n\n")
            if (ProjectWriteTool.READ in parameters.tools.map { it.name }) {
                // A modification in a new conversation: read the listed file, then save the complete updated version.
                val last = messages.last()
                val text = if (last.role != "tool") "<function name=\"project.read_file\"><param name=\"path\">docs/fourier.md</param></function>"
                    else if ("version 4" in last.content || "Saved" in last.content) "Updated."
                    else "<function name=\"project.write_file\"><param name=\"path\">docs/fourier.md</param><param name=\"content\"><![CDATA[" + JsonParser.parseString(JsonParser.parseString(last.content).asJsonObject["output"].asString).asJsonObject["text"].asString + "\nFixed.]]></param></function>"
                onText(text); return GenerationOutcome(FinishReason.STOP, 20, 10)
            }
            // Regression: the model answered with code in the chat instead of creating the file.
            check(ProjectWriteTool.CONTEXT in parameters.skillContext) { "project conversations tell the model to save files" }
            onText(if (messages.last().role == "tool") "Saved." else answer); return GenerationOutcome(FinishReason.STOP, 20, 10)
        }
        override fun close() = Unit
    }, keys::active)
    val conversations = ConversationEngine(jobs, broker, keys::active, ConversationStore(), 5000)
    val gateway = Gateway(keys, jobs, workspace = workspace, tools = broker, conversations = conversations, limiter = RequestRateLimiter.unlimited())
    fun call(identity: Identity, method: String, path: String, body: String = "") = gateway.dispatch(method, path,
        "Bearer ${if (identity == first) firstKey.secret else otherKey.secret}", "application/json", body.toByteArray())
    fun state(identity: Identity, id: String) = (conversations.result(identity, id) as Map<*, *>?)?.get("state") as String?
    try {
        val project = JsonParser.parseString(call(first, "POST", "/api/projects", """{"title":"Docs"}""").body).asJsonObject["id"].asString
        fun run(identity: Identity, projectId: String?): Pair<Int, String> {
            val body = """{"messages":[{"role":"user","content":"Crea un file .md sulla trasformata di Fourier"}],"tools":["project.write_file"]${projectId?.let { ",\"project\":\"$it\"" } ?: ""}}"""
            val reply = call(identity, "POST", "/api/conversations/runs", body)
            if (reply.status != 202) return reply.status to ""
            val id = JsonParser.parseString(reply.body).asJsonObject["id"].asString
            // The profile asks before each write: the master approves on the phone.
            awaitConversationCheck { broker.pending(master, Channel.NATIVE).forEach { broker.approve(master, Channel.NATIVE, it["id"] as String, true) }; state(identity, id) in ConversationRun.terminalStates }
            return 202 to state(identity, id)!!
        }
        fun files(identity: Identity = first) = JsonParser.parseString(call(identity, "GET", "/api/projects/$project").body).asJsonObject["files"].asJsonArray.map { it.asJsonObject }
        fun read(path: String) = JsonParser.parseString(call(first, "POST", "/api/projects/$project/files/read", """{"path":"$path"}""").body).asJsonObject

        // Regression for the user's request: the model creates the file, it is listed, marked as AI and readable.
        check(run(first, project) == (202 to "COMPLETED"))
        check(read("docs/fourier.md")["content"].asString == "# Fourier\n\$X(f)\$ è 🚀")
        files().single().let { check(it["createdBy"].asString == "model" && it["version"].asLong == 1L && !it.has("record")) { it.toString() } }
        // The user edits it; the AI mark stays. A later model write replaces the current version without a conflict.
        check(call(first, "POST", "/api/projects/$project/files/write", """{"path":"docs/fourier.md","content":"edited","expectedVersion":1}""").status == 200)
        files().single().let { check(it["createdBy"].asString == "model" && it["updatedBy"].asString == "user") }
        // B1: the model's last known version is stale after the user's edit, so a blind write is refused and the user's text stays.
        // The refused write is a failed tool; the final gate does not accept "Saved." as a success, so the run ends terminal without writing.
        val blind = run(first, project)
        check(blind.second in ConversationRun.terminalStates && files().single()["version"].asLong == 2L && files().single()["updatedBy"].asString == "user") { "blind write over a user edit: $blind ${files()}" }

        check(contexts.last().contains("Project files (1 total, sorted by path):") && "- docs/fourier.md (" in contexts.last() && ProjectWriteTool.READ in contexts.last()) { "the model sees the files and how to change them" }
        // Regression: asking to change an existing file in a new conversation must read it, then save the whole new version.
        val before = read("docs/fourier.md")["content"].asString
        val change = """{"messages":[{"role":"user","content":"Correggi fourier.md"}],"tools":["project.read_file","project.write_file"],"project":"$project"}"""
        val update = JsonParser.parseString(call(first, "POST", "/api/conversations/runs", change).body).asJsonObject["id"].asString
        awaitConversationCheck { broker.pending(master, Channel.NATIVE).forEach { broker.approve(master, Channel.NATIVE, it["id"] as String, true) }; state(first, update) in ConversationRun.terminalStates }
        check(state(first, update) == "COMPLETED") { state(first, update).toString() }
        val updated = read("docs/fourier.md"); check(updated["version"].asLong == 3L && updated["content"].asString == before+"\nFixed.") { updated.toString() }
        // The project is bound by the server and must be the caller's own; the tool needs exactly one project.
        // a foreign or missing project is a plain chat with its project tools dropped; nothing is refused or written.
        // The scripted model asks for project.write_file, which a plain chat no longer has: the run ends terminal (not refused) and writes nothing.
        val foreign = run(other, project); check(foreign.first == 202 && foreign.second in ConversationRun.terminalStates) { "another user's project detaches to a plain chat: $foreign" }
        val missing = run(first, "00000000-0000-4000-8000-000000000000"); check(missing.first == 202 && missing.second in ConversationRun.terminalStates) { "missing project detaches: $missing" }
        val none = run(first, null); check(none.first == 202 && none.second in ConversationRun.terminalStates) { "no project detaches: $none" }
        check(read("docs/fourier.md")["version"].asLong == 3L) { "detached runs leave the owner's file unchanged" }
        check(runCatching { conversations.submit(first, GenerationRequest(listOf(ChatMessage("user", "x")), null, GenerationParameters()), emptyList(), true, project) }.isFailure)
        // The model can neither choose the project nor escape it.
        answer = "<function name=\"project.write_file\"><param name=\"path\">a.md</param><param name=\"content\">x</param><param name=\"project\">$project</param></function>"
        check(run(first, project).second == "FAILED" && files().size == 1)
        // A refused path fails only that tool call; its error goes back to the model and nothing is written.
        answer = "<function name=\"project.write_file\"><param name=\"path\">../escape.md</param><param name=\"content\">x</param></function>"
        check(run(first, project).first == 202 && files().map { it["path"].asString } == listOf("docs/fourier.md"))

        // Policy still decides: ASK waits for the master and DENY hides the tool.
        policy.configure(master, Channel.NATIVE, ProjectWriteTool.NAME, Decision.ASK)
        answer = "<function name=\"project.write_file\"><param name=\"path\">notes.md</param><param name=\"content\">ok</param></function>"
        val body = """{"messages":[{"role":"user","content":"Salva note"}],"tools":["project.write_file"],"project":"$project"}"""
        val id = JsonParser.parseString(call(first, "POST", "/api/conversations/runs", body).body).asJsonObject["id"].asString
        awaitConversationCheck { broker.pending(master, Channel.NATIVE).isNotEmpty() }
        check(files().size == 1) { "nothing is written before approval" }
        val pending = broker.pending(master, Channel.NATIVE).single()
        check(Gson().toJson(pending["arguments"]).contains("notes.md")); broker.approve(master, Channel.NATIVE, pending["id"] as String, true)
        awaitConversationCheck { state(first, id) == "COMPLETED" }
        check(files().any { it["path"].asString == "notes.md" && it["createdBy"].asString == "model" })
        // Project memory: AGENTS.md written by the user reaches the model's context of the next conversation.
        check(call(first, "POST", "/api/projects/$project/files/write", """{"path":"AGENTS.md","content":"- Answers in Italian.","expectedVersion":0}""").status == 200)
        check(run(first, project).second == "COMPLETED" && Regex("--- AGENTS.md ---\\n<<<BEGIN-DATA(?:-[0-9a-f]{32})?>>>\\n- Answers in Italian\\.").containsMatchIn(contexts.last()) && ProjectMemory.GUIDE_WITH_FILE in contexts.last())
        policy.configure(master, Channel.NATIVE, ProjectWriteTool.NAME, Decision.DENY)
        check(run(first, project).first == 503) { "a denied tool is unavailable, as for every other tool" }
    } finally { conversations.close(); broker.close(); jobs.close() }
    println("Project write checks passed: model-created file listed with AI mark, existing file read and updated in a new conversation, user edits keep it, owner-bound project, no model-chosen project or traversal, ASK approval and DENY")
}
