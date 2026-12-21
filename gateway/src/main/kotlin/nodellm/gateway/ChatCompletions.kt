package nodellm.gateway

import nodellm.core.*

class ChatCompletions(private val engine: JobEngine, private val timeoutMillis: Long = 120_000,
                      maximumConnections: Int = 2, private val streamIdleMillis: Long = CompletionStream.DEFAULT_IDLE_MILLIS,
                      private val personalize: (Identity, GenerationRequest) -> GenerationRequest = { _, request -> request }) {
    /** [maximumConnections] is the limit of one key; all keys together may hold what the queue can: its slots plus its waiting room. */
    private val connections = ConcurrencyGate(maximumConnections) { engine.scheduler.clientSlots + engine.scheduler.clientQueueCapacity }
    init { require(timeoutMillis in 1..600_000 && maximumConnections in 1..4 && streamIdleMillis in 1..600_000) }
    /** Request parsing and response shapes of one compatible API; admission and limits are shared. */
    interface Api {
        fun parse(body: ByteArray): CompletionRequest
        fun stream(request: CompletionRequest): SseFormat
        fun result(session: CompletionSession, text: String, outcome: GenerationOutcome?): Any
    }
    object Chat : Api {
        override fun parse(body: ByteArray) = CompletionRequest.parse(body)
        override fun stream(request: CompletionRequest) = ChatCompletionSse(request.includeUsage)
        override fun result(session: CompletionSession, text: String, outcome: GenerationOutcome?) =
            CompletionJson.result(session.id, session.created, session.model, text, outcome)
    }
    object Messages : Api {
        override fun parse(body: ByteArray) = MessagesRequest.parse(body)
        override fun stream(request: CompletionRequest) = MessagesJson.Sse()
        override fun result(session: CompletionSession, text: String, outcome: GenerationOutcome?) = MessagesJson.result(session, text, outcome)
    }

    object Responses : Api {
        override fun parse(body: ByteArray) = ResponsesRequest.parse(body)
        override fun stream(request: CompletionRequest) = ResponsesJson.Sse()
        override fun result(session: CompletionSession, text: String, outcome: GenerationOutcome?) = ResponsesJson.result(session, text, outcome)
    }

    fun handle(method: String, identity: Identity, type: String?, body: ByteArray, allowStreaming: Boolean, api: Api = Chat): Reply {
        if (method != "POST") return Reply.error(405, "METHOD_NOT_ALLOWED", "Use POST to generate a response.")
        if (!identity.scopes.containsAll(setOf("inference:submit", "jobs:read", "jobs:cancel")))
            return Reply.error(403, "SCOPE_REQUIRED", "The key needs the inference:submit, jobs:read and jobs:cancel scopes.")
        if (type?.substringBefore(';') != "application/json") return Reply.error(415, "JSON_REQUIRED", "JSON is required.")
        if (body.size > 65_536) return Reply.error(413, "BODY_TOO_LARGE", "Request exceeds the 64 KiB limit.")
        val request = try { api.parse(body) } catch (error: SchemaError) {
            return Reply.error(400, error.code, error.message ?: "Invalid structured output format.")
        } catch (error: InvalidField) {
            return Reply.error(400, "INVALID_REQUEST", error.message ?: "Invalid request.")
        } catch (_: RuntimeException) {
            return Reply.error(400, "INVALID_REQUEST", "Invalid request body: send one JSON object with the documented fields and types.")
        }
        if (request.stream && !allowStreaming)
            return Reply.error(400, "STREAM_REQUIRES_HTTP", "Use HTTPS for streaming; the local bridge uses jobs.")
        if (engine.models.isEmpty() && !engine.queuesWithoutModel) return Reply.error(503, "MODEL_NOT_LOADED", "No model loaded.")
        val master = identity.role == Role.MASTER
        if (!master && !connections.tryAcquire(identity.clientId)) return ConcurrencyGate.refusal("COMPLETION_CONNECTION_LIMIT", "Too many simultaneous responses for this key. Try again later.")
        val releaseConnection = { if (!master) connections.release(identity.clientId) }
        var ownedJob: Job? = null
        var session: CompletionSession? = null
        var handedOff = false
        var personalized = request.generation
        try {
            val job = try { engine.submit(identity, personalize(identity, request.generation).also { personalized = it }, Endpoints.CHAT_COMPLETIONS) }
                catch (error: QueueFull) { return Reply.error(429, "QUEUE_FULL", error.message ?: "The queue is full. Try again later.") }
                catch (error: UsageLimit) { return Reply.error(429, "TOKEN_BUDGET_EXCEEDED", error.message ?: "Token budget exhausted.") }
                catch (error: ContextBudgetExceeded) { return Reply.error(400, "CONTEXT_LIMIT", error.message ?: "The request exceeds the context limit.") }
                catch (_: IllegalArgumentException) { return Reply.error(400, "MODEL_UNAVAILABLE", MODEL_UNAVAILABLE) }
                catch (_: IdentityRevoked) { return identityRevoked() }
                catch (_: IllegalStateException) { return Reply.error(503, "ENGINE_UNAVAILABLE", "Engine unavailable.") }
            ownedJob = job
            val current = CompletionSession(engine, identity, job.id, request.generation.model!!, timeoutMillis, releaseConnection, request.stops,
                reasoningPrefix(personalized))
            session = current
            if (request.stream) {
                val reply = Reply(200, "", CompletionStream(current, api.stream(request), streamIdleMillis))
                handedOff = true
                return reply
            }
            current.use {
                val text = StringBuilder()
                while (true) {
                    if (!ClientPresence.connected()) return clientGone()
                    val update = current.next() ?: return Reply.error(403, "IDENTITY_REVOKED", "Credential revoked.")
                    text.append(update.text)
                    if (update.terminal) return if (update.state == JobState.COMPLETED)
                        Reply.json(200, api.result(current, text.toString(), update.outcome))
                    else if (engine.neverStarted(identity, job.id)) modelNotLoadedReply()
                    else if (update.error == PREEMPTED_MESSAGE) Reply.error(503, "PREEMPTED", PREEMPTED_MESSAGE).copy(headers = mapOf("Retry-After" to "5"))
                    else Reply.error(502, "GENERATION_FAILED", update.error ?: "Generation cancelled or interrupted.")
                }
            }
        } catch (error: Exception) {
            EngineFailureLog.unexpected("response setup", error)
            return Reply.error(503, "ENGINE_UNAVAILABLE", "Response setup or engine unavailable.")
        } finally {
            if (!handedOff) {
                val current = session
                if (current != null) current.close()
                else try { ownedJob?.let { engine.cancelOwn(identity, it.id) } } finally { releaseConnection() }
            }
        }
    }
    companion object {
        const val MODEL_UNAVAILABLE = "\"model\" is not loaded on this node. List the ids in GET /v1/models and use one of them."
    }
    /** Restore prompt-provided opening framing with visible text. Interrupted output can remain inside reasoning;
     *  this does not invent a closing marker, answer or successful finish. */
    private fun reasoningPrefix(generation: GenerationRequest): String {
        // The template opens <think> only for a turn that reasons (ReasoningStart); a SHORT turn renders a closed empty block.
        return if (ReasoningStart.prefilled(engine.models, generation)) "<think>\n" else ""
    }
}
