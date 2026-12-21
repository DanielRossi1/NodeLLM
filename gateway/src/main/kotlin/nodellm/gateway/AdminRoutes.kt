package nodellm.gateway

import nodellm.core.*

/**
 * The only administration surface. Gateway routes here exclusively from nativeDispatch;
 * remote clients receive 403 before any of this code runs.
 */
class AdminRoutes(keys: KeyRegistry, private val engine: JobEngine, private val queue: QueuePolicy,
                  private val tools: ToolPolicy, private val control: NodeControl, eraser: UserDataEraser? = null,
                  conversations: ConversationEngine? = null, private val certificateProbe: CertificateProbe = SocketCertificateProbe()) {
    private val clients = ClientAdminRoutes(keys, engine, eraser?.let { UserPurge(keys, engine, conversations, it) })

    fun handle(master: Identity, method: String, path: String, type: String?, body: ByteArray): Reply {
        check(Access.mayAdminister(master, Channel.NATIVE))
        if (body.size > 65_536) return Reply.error(413, "BODY_TOO_LARGE", "Request exceeds 64 KiB.")
        if (method in setOf("POST", "PUT", "PATCH") && type?.substringBefore(';') != "application/json")
            return Reply.error(415, "JSON_REQUIRED", "JSON is required.")
        return try {
            clients.handle(master, method, path, body) ?: ModelAdminRoutes(control).handle(method, path, body) ?: SkillAdminRoutes(control.skillLibrary, control) { control.builtinSkills }.handle(method, path, body) ?:
                McpAdminRoutes(control.mcpServers, certificateProbe, requestPermission = control::requestServicePermission).handle(method, path, body) ?: SandboxAdminRoutes.handle(method, path, body) ?: node(master, method, path, body)
        } catch (error: ModelDataUnavailable) { Reply.error(503,"MODEL_STORAGE_UNAVAILABLE",error.message ?: "Model storage is unavailable.") }
        catch (error: NodeBusy) { Reply.error(409, "NODE_BUSY", error.message ?: "The node is busy.") }
        catch (error: UsageLimit) { Reply.error(400, "INVALID_SETTINGS", error.message ?: "Invalid settings.") }
        catch (error: InvalidField) { Reply.error(400, "INVALID_SETTINGS", error.message ?: "Invalid settings.", error.field) }
        catch (error: ModelNotConfigurable) { speechRefusal(error) }
        catch (_: IllegalArgumentException) { Reply.error(400, "INVALID_SETTINGS", "Invalid values: check the highlighted fields.") }
        catch (error: IllegalStateException) { Reply.error(409, "NODE_STATE", error.message ?: "This operation is not possible now.") }
        catch (_: Exception) { Reply.error(503, "ADMIN_STORAGE_FAILED", "Could not save configuration on the phone.") }
    }

    private fun node(master: Identity, method: String, path: String, body: ByteArray): Reply = when {
        path == "/api/admin/node" && method == "GET" -> Reply.json(200, control.snapshot() + mapOf(
            "engineBusy" to !engine.idle(), "endpoints" to queue.endpoints().mapValues { it.value.name },
            "toolRules" to tools.rules(master, Channel.NATIVE).mapValues { it.value.name },
            "levels" to PriorityLevel.entries.map { it.name }))
        path == "/api/admin/node/stop" && method == "POST" -> { JsonFields(body, emptySet()); control.stopNode(); Reply.json(202, mapOf("stopping" to true)) }
        path == "/api/admin/node/background" && method == "POST" -> { JsonFields(body, emptySet()); control.requestBackgroundExemption(); Reply.json(200, mapOf("opened" to true)) }
        path == "/api/admin/engine" && method == "PUT" -> {
            val fields = JsonFields(body, setOf("contextSize", "threads"))
            val context = fields.int("contextSize"); val threads = fields.int("threads")
            require(context in 128..8192 && threads in 1..32)
            control.configureEngine(context, threads); saved()
        }
        path == "/api/admin/parallel" && method == "PUT" -> {
            val value = JsonFields(body, setOf("parallelRequests")).int("parallelRequests")
            require(value in 1..ParallelSlots.MAXIMUM)
            control.setParallelRequests(value); saved()
        }
        path == "/api/admin/inference-device" && method == "PUT" -> {
            control.setInferenceDevice(JsonFields(body, setOf("device")).string("device", 8).also { require(it == "cpu" || it == "gpu") }); saved()
        }
        path == "/api/admin/speech-residency" && method == "PUT" -> {
            val mode = JsonFields(body, setOf("mode")).string("mode", 16)
            require(SpeechResidencyMode.parse(mode) != null) { "Unknown speech residency mode" }
            control.setSpeechResidency(mode); saved()
        }
        path == "/api/admin/diffusion-device" && method == "PUT" -> {
            control.setDiffusionDevice(JsonFields(body, setOf("device")).string("device", 8).also { require(it == "cpu" || it == "gpu") }); saved()
        }
        path == "/api/admin/inference-device/selftest" && method == "POST" -> { JsonFields(body, emptySet()); control.runGpuSelfTest(); Reply.json(202, mapOf("started" to true)) }
        path == "/api/admin/system-prompt" && method == "PUT" -> {
            control.setSystemPrompt(JsonFields(body, setOf("systemPrompt")).string("systemPrompt", 8000)); saved()
        }
        path == "/api/admin/harness-prompt" && method == "PUT" -> {
            val prompt = JsonFields(body, setOf("prompt")).string("prompt", 16000); require(prompt.isNotBlank())
            control.setHarnessPrompt(prompt); saved()
        }
        path == "/api/admin/app-update/check" && method == "POST" -> { JsonFields(body, emptySet()); control.checkForUpdate(); saved() }
        path == "/api/admin/app-update/start" && method == "POST" -> { JsonFields(body, emptySet()); control.startAppUpdate(); saved() }
        path == "/api/admin/compaction" && method == "PUT" -> {
            val data = JsonInput.objectFrom(body)
            require(data.keySet() == setOf("enabled") && data.get("enabled").isJsonPrimitive && data.getAsJsonPrimitive("enabled").isBoolean)
            control.setCompaction(data.get("enabled").asBoolean); saved()
        }
        path == "/api/admin/port" && method == "PUT" -> {
            val port = JsonFields(body, setOf("port")).int("port")
            require(port in 1024..65535)
            control.setPort(port); saved()
        }
        path == "/api/admin/search-key" && method == "PUT" -> {
            control.setSearchKey(JsonFields(body, setOf("secret")).string("secret", 512).trim()); saved()
        }
        path == "/api/admin/huggingface-key" && method == "PUT" -> {
            control.setHuggingFaceKey(JsonFields(body, setOf("secret")).string("secret", 512).trim()); saved()
        }
        path == "/api/admin/model-limit" && method == "PUT" -> {
            control.setModelLimit(JsonFields(body, setOf("maximumBytes")).long("maximumBytes")); saved()
        }
        path == "/api/admin/model/retune" && method == "POST" -> { JsonFields(body, emptySet()); Reply.json(202, control.retuneThreads()) }
        path == "/api/admin/model/pick" && method == "POST" -> { JsonFields(body, emptySet()); control.pickModel(); Reply.json(202, mapOf("opened" to true)) }
        path == "/api/admin/model/reload" && method == "POST" -> { JsonFields(body, emptySet()); control.reloadModel(); Reply.json(202, mapOf("reloading" to true)) }
        path.startsWith("/api/admin/priorities/") && method == "PUT" -> {
            val level = PriorityLevel.named(JsonFields(body, setOf("level")).string("level", 16))
            queue.configure(master, Channel.NATIVE, path.removePrefix("/api/admin/priorities/"), level); saved()
        }
        path.startsWith("/api/admin/tool-policy/") && method == "PUT" -> {
            val tool = path.removePrefix("/api/admin/tool-policy/")
            require(tool in managedTools)
            tools.configure(master, Channel.NATIVE, tool, Decision.valueOf(JsonFields(body, setOf("decision")).string("decision", 8))); saved()
        }
        else -> Reply.error(404, "NOT_FOUND", "Setting unavailable.")
    }

    private fun saved() = Reply.json(200, mapOf("saved" to true))

    companion object {
        /** The 400 for a settings request on a speech model: the text names the reason instead of the generic invalid-values line. */
        internal fun speechRefusal(error: ModelNotConfigurable): Reply = Reply.error(400, "SPEECH_MODEL", error.message ?: ChatModelFile.SPEECH_MESSAGE)
        val managedTools = listOf("web.search", "web.fetch", *BrowserTool.NAMES.toTypedArray(), UserQuestion.NAME, DocumentReadTool.NAME, CsvTool.NAME, "web.images", CodeRunTool.NAME, ProjectWriteTool.NAME, ProjectWriteTool.READ, ProjectEditTool.NAME, ProjectDeleteTool.NAME, ProjectMoveTool.NAME, ProjectListTool.NAME, ChatSearchTool.NAME, KnowledgeSearchTool.NAME, ChartTool.NAME, DiagramTool.NAME, MathTool.NAME, ModelSkills.CREATE, BuiltinSkills.NAME, "deep.research", "mcp.tools", "mcp.call", "skills.run")
    }
}
