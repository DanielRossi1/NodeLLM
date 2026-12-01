package nodellm.gateway

import nodellm.core.*
import java.util.concurrent.atomic.AtomicInteger

fun contextAdmissionChecks() {
    val actor = Identity("test-context","test-context",Role.USER,Scopes.user)
    val leases = AtomicInteger()
    val backend = object : InferenceBackend {
        override val models = listOf(ModelCapabilities("context-test",true,contextSize=128))
        override fun generate(model: String,messages: List<ChatMessage>,parameters: GenerationParameters,
                              cancelled: () -> Boolean,onText: (String) -> Unit): GenerationOutcome {
            onText("ok"); return GenerationOutcome(FinishReason.STOP,1,1)
        }
        override fun close() = Unit
    }
    JobEngine(PriorityScheduler(QueuePolicy()),backend,admission={ _, _ -> leases.incrementAndGet(); TokenLease {} }).use { engine ->
        for (maximum in listOf(128,129)) {
            val request = GenerationRequest(listOf(ChatMessage("user","Test")),null,GenerationParameters(maximum))
            check(runCatching { engine.submit(actor,request) }.exceptionOrNull() is IllegalArgumentException)
        }
        check(leases.get() == 0 && engine.idle())
        val keys = KeyRegistry(); val master = Identity("master","native",Role.MASTER,Scopes.user)
        val key = keys.issue(master,Channel.NATIVE,"context-client",Scopes.user)
        val gateway = Gateway(keys,engine, limiter = RequestRateLimiter.unlimited())
        val jobsBody = """{"prompt":"Test","parameters":{"maximumTokens":128}}""".toByteArray()
        val completionBody = """{"model":"context-test","messages":[{"role":"user","content":"Test"}],"max_tokens":128}""".toByteArray()
        for ((path,body) in listOf("/api/jobs" to jobsBody,"/v1/chat/completions" to completionBody)) {
            repeat(3) {
                val reply = gateway.dispatch("POST",path,"Bearer ${key.secret}","application/json",body)
                check(reply.status == 400 && reply.body.contains("CONTEXT_LIMIT"))
            }
        }
        check(leases.get() == 0 && engine.idle())
        val job = engine.submit(actor,GenerationRequest(listOf(ChatMessage("user","Test")),null,GenerationParameters(127)))
        val deadline = System.nanoTime()+5_000_000_000L
        while (engine.result(actor,job.id)?.get("state") != JobState.COMPLETED) {
            check(System.nanoTime() < deadline); Thread.sleep(5)
        }
        check(leases.get() == 1)
        val submitOnly = actor.copy(clientId="submit-only",scopes=setOf("inference:submit"))
        val unreadable = engine.submit(submitOnly,GenerationRequest(listOf(ChatMessage("user","Test")),null,GenerationParameters(127)))
        val readlessDeadline = System.nanoTime()+5_000_000_000L
        while (engine.adminJobs(master,Channel.NATIVE).none { it["id"] == unreadable.id && it["state"] == JobState.COMPLETED }) {
            check(System.nanoTime() < readlessDeadline); Thread.sleep(5)
        }
        check(engine.result(submitOnly,unreadable.id) == null && leases.get() == 2)
    }
    println("Context admission checks passed: invalid output before quota/queue, stable completion slots, submit-only jobs finish without read access")
}
