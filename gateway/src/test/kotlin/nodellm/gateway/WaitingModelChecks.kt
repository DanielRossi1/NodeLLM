package nodellm.gateway

import nodellm.core.*
import java.util.concurrent.TimeUnit

private val waitingMaster = Identity("master", "native", Role.MASTER, Scopes.user)

/** A runtime whose loaded models change, as a load or unload does on the phone. */
private class LoadableBackend : InferenceBackend {
    @Volatile override var models: List<ModelCapabilities> = emptyList()
    override fun generate(model: String, messages: List<ChatMessage>, parameters: GenerationParameters,
                          cancelled: () -> Boolean, onText: (String) -> Unit): GenerationOutcome {
        onText("loaded answer"); return GenerationOutcome(FinishReason.STOP)
    }
    override fun close() = Unit
}

private fun waitUntil(condition: () -> Boolean) {
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
    while (!condition()) { check(System.nanoTime() < deadline) { "Condition not reached" }; Thread.sleep(5) }
}

/** Requests sent while no model is loaded wait in the queue, run once a model is ready, and fail clearly when none comes. */
fun waitingModelChecks() {
    val keys = KeyRegistry()
    val identity = keys.authenticate(keys.issue(waitingMaster, Channel.NATIVE, "waiting", setOf("inference:submit", "jobs:read")).secret)!!
    val backend = LoadableBackend()
    var wanted = 0
    // The master is an identity of Role.MASTER; API keys always resolve to Role.USER.
    val engine = JobEngine(PriorityScheduler(QueuePolicy()), backend, { true }, modelWanted = { wanted++ }, queuesWithoutModel = true)
    check(engine.millisSinceGenerationEnd() == null) { "no generation has ended yet" }
    val request = GenerationRequest.parse("""{"model":"test","prompt":"hi","parameters":{"maximumTokens":8}}""".toByteArray())
    try {
        val parked = engine.submit(waitingMaster, request)
        check(engine.result(waitingMaster, parked.id)?.get("waitingForModel") == true)
        check(engine.result(waitingMaster, parked.id)?.get("state") == JobState.QUEUED)
        check(wanted == 1) { "The master's selected model is requested once" }
        check(engine.idle()) { "A parked request must not block loading a model" }
        Thread.sleep(50)
        check(engine.result(waitingMaster, parked.id)?.get("state") == JobState.QUEUED)
        engine.reconfigure { backend.models = listOf(ModelCapabilities("test", true)) }
        waitUntil { engine.result(waitingMaster, parked.id)?.get("state") == JobState.COMPLETED }
        check(engine.result(waitingMaster, parked.id)?.get("output") == "loaded answer")
        check(engine.result(waitingMaster, parked.id)?.get("waitingForModel") == false)
        // The thread sweep waits after a generation ends: the timestamp is set once a generation has finished.
        check(engine.millisSinceGenerationEnd()?.let { it >= 0 } == true) { "a finished generation starts the quiet period" }
    } finally { engine.close() }
    // Timeout without any model: the request expires with the explicit no-model message, not a generic failure.
    var now = 0L
    val expiring = JobEngine(PriorityScheduler(QueuePolicy()), LoadableBackend(), keys::active, clock = { now }, queuesWithoutModel = true)
    try {
        val job = expiring.submit(identity, request, timeoutMillis = 10)
        now = 1_000
        expiring.expire()
        check(expiring.result(identity, job.id)?.get("error") == NO_MODEL_ERROR) { expiring.result(identity, job.id).toString() }
    } finally { expiring.close() }
    // Client route: the completion waits its timeout, then answers 503 MODEL_NOT_LOADED with Retry-After.
    val client = keys.issue(waitingMaster, Channel.NATIVE, "client", Scopes.user).secret
    val body = """{"model":"test","messages":[{"role":"user","content":"hi"}]}""".toByteArray()
    val queued = Gateway(keys, JobEngine(PriorityScheduler(QueuePolicy()), LoadableBackend(), keys::active, queuesWithoutModel = true), completionTimeoutMillis = 300)
    val reply = queued.dispatch("POST", "/v1/chat/completions", "Bearer $client", "application/json", body)
    check(reply.status == 503 && reply.body.contains("MODEL_NOT_LOADED") && reply.headers["Retry-After"] == "30") { reply.body }
    // A runtime that never queues (host dev server) answers at once.
    val immediate = Gateway(keys, JobEngine(PriorityScheduler(QueuePolicy()), LoadableBackend(), keys::active), completionTimeoutMillis = 300)
    check(immediate.dispatch("POST", "/v1/chat/completions", "Bearer $client", "application/json", body).status == 503)
    // Only the master may start a load: a client's parked request leaves the load hook untouched.
    var clientWanted = 0
    val clientEngine = JobEngine(PriorityScheduler(QueuePolicy()), LoadableBackend(), { true }, modelWanted = { clientWanted++ }, queuesWithoutModel = true)
    try {
        val clientIdentity = keys.authenticate(client)!!
        clientEngine.submit(clientIdentity, request)
        check(clientWanted == 0) { "A client request must not start a model load" }
        clientEngine.submit(waitingMaster, request)
        check(clientWanted == 1) { "The master's parked request asks for the remembered model" }
    } finally { clientEngine.close() }
    // Automatic load failure: the parked master request ends with the reason, not a timeout.
    val failing = JobEngine(PriorityScheduler(QueuePolicy()), LoadableBackend(), keys::active, queuesWithoutModel = true)
    try {
        val job = failing.submit(identity, request, timeoutMillis = 60_000)
        failing.failWaiting("The remembered model could not be loaded: test.")
        check(failing.result(identity, job.id)?.get("error") == "The remembered model could not be loaded: test.") { failing.result(identity, job.id).toString() }
        check(failing.result(identity, job.id)?.get("waitingForModel") == false)
    } finally { failing.close() }
    // Phone route /api/jobs: a request with no model is accepted into the queue; the host dev server still answers 503.
    val jobBody = """{"model":"test","prompt":"hi","parameters":{"maximumTokens":8}}""".toByteArray()
    val phoneJobs = Gateway(keys, JobEngine(PriorityScheduler(QueuePolicy()), LoadableBackend(), keys::active, queuesWithoutModel = true))
    check(phoneJobs.dispatch("POST", "/api/jobs", "Bearer $client", "application/json", jobBody).status == 202)
    check(immediate.dispatch("POST", "/api/jobs", "Bearer $client", "application/json", jobBody).status == 503)
    // Boot restore: a parked request waits while the switch runs and is not ended by the failed switch itself;
    // the caller then ends it with the restore's reason, so it never times out silently.
    val restoring = JobEngine(PriorityScheduler(QueuePolicy()), LoadableBackend(), keys::active, queuesWithoutModel = true)
    try {
        val job = restoring.submit(identity, request, timeoutMillis = 60_000)
        runCatching { restoring.reconfigure { check(restoring.switchingModel()) { "switch flag not set"}; error("restore failed") } }
        check(restoring.result(identity, job.id)?.get("state") == JobState.QUEUED) { "a failed switch must not end the parked request by itself" }
        val reason = ParkedModelWake.loadFailure("restore failed")
        restoring.failWaiting(reason)
        check(restoring.result(identity, job.id)?.get("error") == reason) { restoring.result(identity, job.id).toString() }
    } finally { restoring.close() }
    println("WaitingModelChecks passed")
}

fun main() = waitingModelChecks()
