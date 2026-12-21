package nodellm.gateway

import nodellm.core.*

class Gateway(private val keys: KeyRegistry, val engine: JobEngine,
              completionTimeoutMillis: Long = 120_000,
              private val workspace: UserWorkspace = UserWorkspace(),
              private val tools: ToolBroker? = null,
              private val conversations: ConversationEngine? = null,
              private val admin: AdminRoutes? = null,
              private val attachments: Attachments? = null,
              private val prompts: PromptStore = PromptStore(),
              private val activity: ActivityStore = ActivityStore(),
              skillContext: (Identity, Set<String>?) -> String = { _, _ -> "" }, private val skills: SkillRoutes? = null,
              private val knowledge: KnowledgeBase? = null,
              private val nodeInfo: () -> Map<String, Any> = { emptyMap() },
              private val limiter: RequestRateLimiter = RequestRateLimiter(),
              private val polls: RequestRateLimiter = RequestRateLimiter(RequestLimits.POLL_PER_KEY_PER_MINUTE),
              private val attachmentTransfers: RequestRateLimiter = RequestRateLimiter(RequestLimits.ATTACHMENT_PER_KEY_PER_MINUTE, RequestLimits.ATTACHMENT_BURST), private val images: ImageEngine? = null,
              private val speech: SpeechService? = null, private val activeSpeech: ActiveSpeechModel? = null,
              /** Text-to-speech jobs (docs/tts-plan.md); null when the runtime has no voice engine. */
              private val tts: TtsService? = null,
              /** The phone's own language tag (the master's speech default when the profile says Automatic); null when unknown. */
              private val phoneLanguage: () -> String? = { null }) {
    private val personal = WorkspaceRoutes(workspace, skillContext, { engine.models.firstOrNull()?.defaultGeneration }, conversations?.let(::ConversationRunCleanup) ?: RunOwnerCleanup.NONE) { identity -> if (identity.role == Role.MASTER) masterOutputLimit() else keys.requestMaximum(identity) ?: 512 }
    private val admissions = AdmissionRoutes()
    private val completions = ChatCompletions(engine, completionTimeoutMillis, personalize = { identity, request -> personal.personalize(identity, request, skills?.selection(identity, null, true)) })
    private val tokens = TokenRoutes(engine, { identity, request -> personal.personalize(identity, request, skills?.selection(identity, null, true)) })
    private val promptRoutes = PromptRoutes(prompts); private val toolRoutes = ToolRoutes(tools); private val knowledgeRoutes = KnowledgeRoutes(knowledge)
    private val audioCalls = ConcurrencyGate(TranscriptionRoutes.AUDIO_CALLS_PER_KEY)
    private val attachmentRoutes = AttachmentRoutes(attachments); private val conversationRoutes by lazy { ConversationRoutes(conversations, personal, knowledge, ::expand, skills, attachments?.images) }; private val imageRoutes = ImageRoutes(images, images?.attachments)
    private fun speechPreference(identity: Identity): String? =
        SpeechLanguage.preferred(workspace.profile(identity.userId), if (identity.role == Role.MASTER) phoneLanguage() else null)
    private val speechSessions = SpeechLanguageSessions()
    private val transcriptionRoutes = TranscriptionRoutes(speech, ::speechPreference,
        { activeSpeech?.current()?.multilingual ?: true }, speechSessions, audioCalls)
    private val speechSynthesisRoutes = SpeechSynthesisRoutes(tts, ::speechPreference, audioCalls)
    private val voiceRoutes by lazy { VoiceRoutes(speech, conversations, ::startConversationRun, ::speechPreference, { activeSpeech?.current()?.multilingual ?: true }, { tts?.speakHint() ?: emptyMap() }, speechSessions) }
    /** The voice turn of `POST /api/voice/turn` for the app's own hands-free loop (no HTTP): see [VoiceRoutes.startInProcess]. */
    fun startVoiceTurn(identity: Identity, audio: DecodedAudio, language: String?, requestJson: String?, session: String? = null): VoiceStart = voiceRoutes.startInProcess(identity, audio, language, requestJson, session)
    fun voiceTurnFinished(turn: VoiceTurn) = voiceRoutes.finished(turn)

    companion object {
        private val OBSERVED_PATH = Regex("/api/(?:jobs|conversations/runs)/([0-9a-f-]{36})")
        /** `Authorization: Bearer …`, or the `x-api-key` header sent by Messages API SDKs; Authorization wins. */
        fun credential(authorization: String?, apiKey: String?): String? = authorization ?: apiKey?.let { "Bearer $it" }
    }
    /** Null when the bearer key may proceed, otherwise the 401 to send before reading the body. */
    fun rejection(authorization: String?): Reply? {
        val inspected = authorization?.takeIf { it.startsWith("Bearer ") }?.removePrefix("Bearer ")?.let(keys::inspect)
        return when (inspected?.second) {
            KeyStatus.ACTIVE -> null
            KeyStatus.SUSPENDED -> Reply.error(401, "KEY_SUSPENDED", "The key is suspended by the host phone. Ask the master to reactivate it.")
            KeyStatus.EXPIRED -> Reply.error(401, "KEY_EXPIRED", "The key has expired. Ask for a new expiry date or a new key.")
            KeyStatus.REVOKED -> Reply.error(401, "KEY_REVOKED", "The key was revoked and can no longer be used.")
            else -> Reply.error(401, "UNAUTHORIZED", "Missing, invalid or revoked key.")
        }
    }
    /**
     * Authentication plus the key's request budget, answered before the body is read: a rejected or rate-limited request never costs a read
     * of up to the route's body limit. A request that passes must then be dispatched with `preflighted = true` so it is not counted twice.
     */
    fun preflight(method: String, path: String, authorization: String?): Reply? {
        rejection(authorization)?.let { return it }
        val secret = authorization?.removePrefix("Bearer ") ?: return Reply.error(401, "UNAUTHORIZED", "Missing, invalid or revoked key.")
        val identity = keys.authenticate(secret) ?: return Reply.error(401, "UNAUTHORIZED", "Missing, invalid or revoked key.")
        if (identity.role != Role.MASTER) budget(method, path).take(secret)?.let { return Reply.rateLimited(it) }
        return null
    }
    fun dispatch(method: String, path: String, authorization: String?,
                 contentType: String?, body: ByteArray = byteArrayOf(), allowStreaming: Boolean = true, preflighted: Boolean = false,
                 /** Whether the HTTP client is still connected; routes that block a worker on a job stop it when this turns false (see [ClientPresence]). */
                 connected: () -> Boolean = { true }): Reply {
        if (!preflighted) preflight(method, path, authorization)?.let { return it }
        val secret = authorization?.removePrefix("Bearer ") ?: return Reply.error(401, "UNAUTHORIZED", "Missing, invalid or revoked key.")
        val identity = keys.authenticate(secret) ?: return Reply.error(401, "UNAUTHORIZED", "Missing, invalid or revoked key.")
        return ClientPresence.with(connected) { route(identity, method, path, contentType, body, allowStreaming, false) }
    }
    private fun budget(method: String, path: String) = when (RequestLimits.budgetOf(method, path)) {
        RequestBudget.GENERATION -> limiter; RequestBudget.STATUS_POLL -> polls; RequestBudget.ATTACHMENT_TRANSFER -> attachmentTransfers }
    /** Only the native adapter supplies this identity; HTTP has no switch or key for master. */
    /** Output ceiling for the phone master: the loaded context minus one token (client keys keep their own limit). */
    private fun masterOutputLimit() = engine.models.firstOrNull()?.contextSize?.let { (it - 1).coerceIn(1, RuntimeLimits.MAX_OUTPUT) } ?: 2048
    /** The native watch reads a job by ID outside route(): it counts as the owner having the correlation. */
    fun observed(identity: Identity, id: String) = admissions.observed(identity, id)
    fun nativeDispatch(identity: Identity, method: String, path: String, contentType: String?, body: ByteArray = byteArrayOf()): Reply {
        check(Access.mayAdminister(identity, Channel.NATIVE)); return route(identity, method, path, contentType, body, false, true)
    }
    private fun route(identity: Identity, method: String, path: String, contentType: String?,
                      received: ByteArray, allowStreaming: Boolean, native: Boolean): Reply {
        if (!AttachmentRoutes.isChunk(method, path) && !AudioPaths.isUpload(method, path) && runCatching { JsonDepth.enforce(received) }.isFailure)
            return Reply.error(400, "JSON_TOO_DEEP", "JSON nesting exceeds ${JsonDepth.MAXIMUM} levels.")
        admissions.handle(identity, method, path, contentType, received) { clean ->
            route(identity, method, path, contentType, clean, allowStreaming, native)
        }?.let { return it }
        if (method == "GET") OBSERVED_PATH.matchEntire(path)?.let { admissions.observed(identity, it.groupValues[1]) }
        // A saved preset only supplies default parameters; explicit ones in the request win.
        val body = if (method == "POST" && path == "/api/jobs") // Tool runs: not yet, until the chat shows the preset.
            try { prompts.applyPreset(identity.userId, received) } catch (error: PresetChanged) {
                return Reply.error(409, "PRESET_CHANGED", error.message ?: "The preset changed.")
            } catch (error: IllegalArgumentException) {
                return Reply.error(400, "PRESET_UNAVAILABLE", error.message ?: "Invalid preset.") }
            else received
        (promptRoutes.handle(identity, method, path, contentType, body) ?: skills?.handle(identity, method, path, contentType, body))?.let { return it }
        personal.handle(identity, method, path, contentType, body)?.let { return it }
        toolRoutes.handle(identity, native, method, path, contentType, body)?.let { return it }
        tokens.handle(identity, method, path, contentType, body)?.let { return it }
        attachmentRoutes.handle(identity, method, path, contentType, body)?.let { return it }; imageRoutes.handle(identity, method, path, contentType, body)?.let { return it }
        transcriptionRoutes.handle(identity, method, path, contentType, body)?.let { return it }
        speechSynthesisRoutes.handle(identity, method, path, body)?.let { return it }
        voiceRoutes.handle(identity, method, path, contentType, body, allowStreaming)?.let { return it }
        knowledgeRoutes.handle(identity, method, path, body)?.let { return it }
        conversationRoutes.handle(identity, method, path, contentType, body)?.let { return it }
        return when {
            path == "/api/activity" && method == "GET" -> ActivityRoutes.view(identity, activity, workspace, attachments?.store)
            path == "/api/session" && method == "GET" -> Reply.json(200,
                mapOf("userId" to identity.userId, "role" to identity.role, "scopes" to identity.scopes.sorted(), "nativeMasterAccess" to native,
                    "maximumTokens" to if (native) masterOutputLimit() else keys.requestMaximum(identity), "dailyTokenLimit" to keys.ownLimits(identity)?.second, "dailyUsedTokens" to keys.ownLimits(identity)?.third))
            path == "/api/me/limits" && method == "PATCH" -> meLimits(keys, identity, body)
            path == "/api/capabilities" && method == "GET" -> Reply.json(200,
                mapOf("runtimeReady" to engine.models.isNotEmpty(), "models" to engine.models,
                    "imageInput" to (attachments?.imageInputReason() == null && attachments != null), "videoInput" to false,
                    "imageInputReason" to if (native) attachments?.imageInputReason() else null,"documentInput" to (attachments!=null), "imageModel" to images?.loaded?.let { mapOf("id" to it.id, "name" to it.name, "family" to it.family) }, "speechToText" to (speech?.status(native) ?: mapOf("available" to false, "reason" to "Speech-to-text is unavailable on this runtime.")),
                    "textToSpeech" to (tts?.status(native) ?: mapOf("available" to false, "code" to TtsEngineHolder.CODE_ENGINE_UNAVAILABLE, "reason" to "Text-to-speech is unavailable on this runtime.")),
                    "tools" to (tools?.definitions(identity)?.filter { it["available"] == true }?.map { it["id"] } ?: emptyList<String>())))
            path == "/api/status" -> if (native && method == "GET") Reply.json(200, nodeInfo())
                else Reply.error(403, "NATIVE_MASTER_REQUIRED", "Server status is restricted to the app on the phone.")
            path == "/v1/models" && method == "GET" -> Reply.json(200,
                mapOf("object" to "list", "data" to engine.models.map { mapOf("id" to it.id, "object" to "model") }))
            path == "/api/jobs" && method == "GET" -> Reply.json(200, mapOf("jobs" to engine.scheduler.list(identity).map(ClientJobView::of)))
            path == "/api/jobs" && method == "POST" -> submit(identity, contentType, body)
            path.startsWith("/api/jobs/") -> job(method, path, identity)
            path.startsWith("/api/admin") -> if (!native) Reply.error(403, "NATIVE_MASTER_REQUIRED", "Advanced settings are available only on the phone.")
                else admin?.handle(identity, method, path, contentType, body)
                    ?: Reply.error(503, "ADMIN_UNAVAILABLE", "Administration is unavailable on this runtime.")
            path == "/v1/chat/completions" -> completions.handle(method, identity, contentType, body, allowStreaming)
            path == "/v1/messages" -> completions.handle(method, identity, contentType, body, allowStreaming, ChatCompletions.Messages)
            path == "/v1/responses" -> completions.handle(method, identity, contentType, body, allowStreaming, ChatCompletions.Responses)
            else -> Reply.error(404, "NOT_FOUND", "Endpoint unavailable.")
        }
    }

    /** A voice turn starts its model run through the same route as a typed message. */
    private fun startConversationRun(identity: Identity, body: ByteArray): Reply =
        conversationRoutes.handle(identity, "POST", "/api/conversations/runs", "application/json", body) ?: Reply.error(503, "CONVERSATIONS_UNAVAILABLE", "The orchestrator is unavailable on this runtime.")

    private fun job(method: String, path: String, identity: Identity): Reply {
        val id = path.removePrefix("/api/jobs/")
        if (method == "DELETE") return if (engine.cancel(identity, id)) Reply.json(200, mapOf("cancelled" to true)) else missing()
        if (method != "GET") return missing()
        return engine.result(identity, id)?.let { Reply.json(200, it) } ?: images?.result(identity, id)?.let { Reply.json(200, it) } ?: missing()
    }
    private fun missing() = Reply.error(404, "NOT_FOUND", "Job unavailable.")

    /** Inlines attachment text within a character budget derived from the loaded context (≈3 characters per token). */
    private fun expand(identity: Identity, request: GenerationRequest): GenerationRequest {
        if (request.attachments.isEmpty()) return request
        val service = attachments ?: throw IllegalArgumentException("Attachments are unavailable on this node.")
        val context = engine.models.firstOrNull { request.model == null || it.id == request.model }?.contextSize ?: 2048
        return service.expand(identity.userId, request, ((context - request.parameters.maximumTokens - 256) * 3).coerceIn(500, 24_000))
    }

    private fun submit(identity: Identity, contentType: String?, body: ByteArray): Reply {
        if ("inference:submit" !in identity.scopes)
            return Reply.error(403, "SCOPE_REQUIRED", "Inference permission is missing.")
        if (contentType?.substringBefore(';') != "application/json")
            return Reply.error(415, "JSON_REQUIRED", "Content-Type application/json is required.")
        if (body.size > 65_536) return Reply.error(413, "BODY_TOO_LARGE", "Request exceeds the 64 KiB limit.")
        val submission: JobSubmission
        val request = try { submission = JobSubmission.parse(body); GenerationRequest.parse(submission.body) } catch (error: InvalidField) {
            return Reply.error(400, "INVALID_REQUEST", error.message ?: "Invalid request.")
        } catch (_: RuntimeException) {
            return Reply.error(400, "INVALID_REQUEST", "Invalid message, parameters or timeoutMillis (integer 1–600000).")
        }
        if (engine.models.isEmpty() && !engine.queuesWithoutModel) return Reply.error(503, "MODEL_NOT_LOADED",
            "No model loaded. The request was neither queued nor executed.")
        val expanded = try { expand(identity, request) } catch (error: IllegalArgumentException) {
            return Reply.error(400, "ATTACHMENT_UNAVAILABLE", error.message ?: "Attachment is unusable.")
        }
        return try { Reply.json(202, engine.admission(engine.submit(identity, personal.personalize(identity, expanded, skills?.selection(identity, null, true)), timeoutMillis = submission.timeoutMillis))) }
        catch (error: QueueFull) { Reply.error(429, "QUEUE_FULL", error.message ?: "The queue is full. Try again later.") }
        catch (error: UsageLimit) { return Reply.error(429, "TOKEN_BUDGET_EXCEEDED", error.message ?: "Token budget exhausted.") }
        catch (error: ContextBudgetExceeded) { Reply.error(400, "CONTEXT_LIMIT", error.message ?: "The request exceeds the context limit.") }
        catch (_: IllegalArgumentException) { Reply.error(400, "MODEL_UNAVAILABLE", ChatCompletions.MODEL_UNAVAILABLE) }
        catch (_: IdentityRevoked) { identityRevoked() }
        catch (error: Exception) { EngineFailureLog.unexpected("submission", error); Reply.error(503, "ENGINE_UNAVAILABLE", "Engine or personal preferences unavailable.") }
    }
}
