package nodellm.gateway

import nodellm.core.*

class ConversationRoutes(private val conversations: ConversationEngine?, private val personal: WorkspaceRoutes,
                         private val knowledge: KnowledgeBase? = null,
                         private val expand: (Identity, GenerationRequest) -> GenerationRequest = { _, request -> request },
                         private val skills: SkillRoutes? = null, private val images: AttachmentImages? = null) {
    init {
        conversations?.projectAlive = { identity, id -> personal.ownsProject(identity, id) }
        conversations?.projectFiles = { identity, id -> runCatching { personal.projectEntries(identity, id).mapTo(HashSet()) { it.path } }.getOrNull() }
    }
    fun handle(identity: Identity, method: String, path: String, type: String?, body: ByteArray): Reply? {
        if (path != "/api/conversations/runs" && !path.startsWith("/api/conversations/runs/")) return null
        val engine = conversations ?: return Reply.error(503, "CONVERSATIONS_UNAVAILABLE", "The orchestrator is unavailable on this runtime.")
        return try {
            if (body.size > 65_536) return Reply.error(413, "BODY_TOO_LARGE", "Request exceeds 64 KiB.")
            when {
                path == "/api/conversations/runs" && method == "GET" -> Reply.json(200, mapOf("runs" to engine.list(identity)))
                path == "/api/conversations/runs" && method == "POST" -> {
                    if (type?.substringBefore(';') != "application/json") return Reply.error(415, "JSON_REQUIRED", "JSON is required.")
                    val data = JsonInput.objectFrom(body)
                    val requestedTools = data.remove("tools")?.asJsonArray?.map { value ->
                        require(value.isJsonPrimitive && value.asJsonPrimitive.isString); value.asString
                    } ?: emptyList()
                    // The composer's skill selection for this chat; absent means the user's default. Never a permission.
                    val requestedSkills = SkillSelection.parse(data.remove("skills"))
                    val requestedProject = data.remove("project")?.let { require(it.isJsonPrimitive && it.asJsonPrimitive.isString); it.asString }
                    // A deleted or foreign project makes this a plain chat: no error, and its project tools are dropped.
                    val live = ProjectDetachment.resolve(requestedProject, { personal.ownsProject(identity, it) }) { personal.projectEntries(identity, it) }
                    val project = live?.first
                    val requested = ProjectDetachment.tools(requestedTools, project) { engine.needsProject(it) }
                    // A spoken turn (voice route, hands-free): its language and spoken style become a note of the latest turn. Never a permission.
                    val voice = data.remove("voice")?.let { value -> require(value.isJsonObject); VoiceTurnNote.text(value.asJsonObject.get("language")?.takeIf { it.isJsonPrimitive }?.asString) }
                    val chatId = data.remove("chat")?.let { require(it.isJsonPrimitive && it.asJsonPrimitive.isString); it.asString }
                    val available = engine.available(identity)
                    val research = DeepResearch.expand(requested, available)
                    val previous = data.remove("previousRun")?.let { require(it.isJsonPrimitive && it.asJsonPrimitive.isString); it.asString }
                    // A foreign or deleted chat is malformed for a new request; a continuation may still run from its journal, or expire below.
                    val chat = chatId?.takeIf { personal.ownsChat(identity, it) }
                    require(chatId == null || chat != null || previous != null) { "Unknown chat." }
                    // Typed URLs are read before attachment text is inlined: a URL inside an uploaded document is never trusted.
                    val parsed = GenerationRequest.parse(data.toString().toByteArray())
                    val typed = FetchProvenance.typed(parsed.messages)
                    // An attachment the node cannot give the model (no vision projector, still preparing, not the owner's) says so, instead of a generic 400.
                    var generation = try { expand(identity, parsed) } catch (error: InvalidField) { throw error } catch (error: IllegalArgumentException) {
                        return Reply.error(400, "ATTACHMENT_UNAVAILABLE", error.message ?: "Attachment is unusable.") }
                    var carried = emptySet<String>()
                    if (previous != null) {
                        require(generation.messages.size == 1)
                        // An evicted run journal is rebuilt from the saved chat; the tool turns of that run are not replayed. The saved chat holds the
                        // text the user typed, so it is compared with the request before attachments were inlined into it (regression: always 409 with a document).
                        val earlier = try { engine.previous(identity, previous, images) } catch (_: ConversationExpired) {
                            ContinuationHistory.rebuild(personal, identity, chat, parsed.messages.single().content, images) }
                        generation = generation.copy(messages = earlier + generation.messages)
                        carried = engine.typedUrls(identity, previous)
                    }
                    // chat.search only when the saved chat holds at least one exchange this request does not carry; the app saves the
                    // answer placeholder before sending, so one extra message is normal (regression: 5 useless searches in a new chat).
                    val beyond = chat != null && personal.chatMessageCount(identity, chat) > generation.messages.size + 1
                    // A damaged library index disables its search tool, not the owner's conversations.
                    val library = try { knowledge?.list(identity.userId) } catch (_: KnowledgeIndexInvalid) { null }
                    // The user's own words decide: attached document text is inlined into the same turn and must never offer a tool.
                    val saveSkill = SkillSaveRequest.asked(parsed.messages, parsed.parameters) || engine.skillSaveEnabled(identity)
                    val effectiveSkills = requestedSkills ?: chat?.let { skills?.saved(identity, it) }
                    val selected: Set<String>? = skills?.selection(identity, effectiveSkills, BuiltinSkills.NAME in available)
                    if (chat != null && requestedSkills != null) selected?.let { skills?.remember(identity, chat, it) }
                    val names = ModelToolCatalog.forConversation(DefaultChatTools.withoutEmptyGuideIndex(((research ?: requested) + automatic(requested, beyond, library?.isNotEmpty() == true, saveSkill, VisualFormatting.kind(parsed.messages.lastOrNull { it.role == "user" }?.content ?: ""))
                        .filter { it in available } + workTools(project, available)).distinct().filter { it != KnowledgeSearchTool.NAME || library != null }, selected), generation.messages)
                    val indexSelected = if (engine.decision(identity, BuiltinSkills.NAME) == Decision.DENY) emptySet() else selected
                    val personalized = personal.personalize(identity, generation, indexSelected).let { request ->
                        if (live == null) request else live.let { (id, files) -> val canWrite = ProjectWriteTool.NAME in names
                            request.copy(parameters = ProjectWriteTool.withContext(request.parameters, files, canWrite, ProjectMemory.context(files.map { it.path }, canWrite) { personal.projectText(identity, id, it) })) } }
                        .let { request -> if (research == null) request else request.copy(parameters = DeepResearch.withContext(request.parameters)) }
                        .let { request -> if (KnowledgeSearchTool.NAME !in names) request else request.copy(parameters =
                            KnowledgeSearchTool.withContext(request.parameters, library!!.map { it.name })) }
                        .let { request -> skills?.preload(identity, request, if (BuiltinSkills.NAME in available && engine.toolAllowed(identity, BuiltinSkills.NAME)) selected else emptySet()) ?: request }
                        .let { request -> if (voice == null) request else request.copy(parameters = request.parameters.copy(
                            turnNotes = listOf(request.parameters.turnNotes, voice).filter { it.isNotBlank() }.joinToString("\n\n"))) }
                    // Work runs get the full step and call budget so a fix-run-fix cycle fits; chat keeps its defaults.
                    val steps = when { project != null -> ConversationGuards.MAXIMUM_STEPS; research != null -> DeepResearch.STEPS; else -> null }
                    val calls = when { project != null -> ConversationGuards.MAXIMUM_CALLS; research != null -> DeepResearch.CALLS; else -> null }
                    Reply.json(202, engine.submit(identity, personalized, names, personal.historyEnabled(identity), project, chat, steps, calls, typed + carried, previous, selected))
                }
                path.startsWith("/api/conversations/runs/") -> {
                    val id = path.removePrefix("/api/conversations/runs/")
                    java.util.UUID.fromString(id)
                    when (method) {
                        "GET" -> engine.result(identity, id)?.let { Reply.json(200, it) } ?: missing()
                        "DELETE" -> if (engine.cancel(identity, id)) Reply.json(200, mapOf("cancelled" to true)) else missing()
                        else -> Reply.error(405, "METHOD_NOT_ALLOWED", "Method not supported.")
                    }
                }
                else -> Reply.error(405, "METHOD_NOT_ALLOWED", "Method not supported.")
            }
        } catch (error: ToolDenied) { Reply.error(403, "TOOL_DENIED", error.message!!) }
        catch (error: ToolUnavailable) { Reply.error(503, "TOOL_UNAVAILABLE", error.message!!) }
        catch (error: QueueFull) { Reply.error(429, "CONVERSATION_QUEUE_FULL", error.message!!) }
        catch (error: ConversationExpired) { Reply.error(409, "CONTINUATION_EXPIRED", error.message!!) }
        catch (error: InvalidField) { Reply.error(400, "INVALID_CONVERSATION", error.message ?: "Invalid conversation request.") }
        catch (_: IllegalArgumentException) { Reply.error(400, "INVALID_CONVERSATION", "Invalid messages, tools or continuation.") }
        catch (_: Exception) { Reply.error(503, "CONVERSATION_UNAVAILABLE", "The orchestrator or journal is unavailable.") }
    }
    private fun missing() = Reply.error(404, "NOT_FOUND", "Conversation unavailable.")
    companion object {
        /** Work conversations always offer code.run and the project file listing (no composer toggle), when the node's policy makes them available.
         *  The server adds them itself: a client list without them must not leave the model calling a tool that was never offered. */
        fun workTools(project: String?, available: Set<String>): List<String> =
            listOf(CodeRunTool.NAME, ProjectListTool.NAME).filter { project != null && it in available }
        /** Policy-checked tools added without a toggle: archive search when the saved chat holds turns beyond the request, saving a skill when [saveSkill]
         *  holds (the turn asks for one or the master allows it; the master approves each save unless allowed) next to the skill reader, library search
         *  when the user has documents, the calculator in every default chat, and the matching visual tool only for an explicit chart or diagram request. */
        fun automatic(requested: List<String>, archiveBeyondRequest: Boolean, library: Boolean, saveSkill: Boolean, visual: String? = null) = listOfNotNull(
            ChatSearchTool.NAME.takeIf { archiveBeyondRequest && requested.isNotEmpty() }, ModelSkills.CREATE.takeIf { BuiltinSkills.NAME in requested && saveSkill },
            KnowledgeSearchTool.NAME.takeIf { requested.isNotEmpty() && library }, MathTool.NAME.takeIf { DefaultChatTools.offersDefaults(requested) },
            ChartTool.NAME.takeIf { visual == "chart" }, DiagramTool.NAME.takeIf { visual == "diagram" })
    }
}
