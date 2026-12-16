package nodellm.gateway

import com.google.gson.JsonParser
import nodellm.core.*
import java.util.UUID

/** F4: /api/jobs shows a client only its own job fields. F7: one client cannot fill the shared receipt pool. */
fun main() {
    val keys = KeyRegistry()
    val master = Identity("master", "native-master", Role.MASTER, Scopes.user)
    val issued = keys.issue(master, Channel.NATIVE, "reader", Scopes.user)
    val reader = keys.authenticate(issued.secret)!!
    val queue = QueuePolicy(keys::priority)
    JobEngine(PriorityScheduler(queue), null).use { engine ->
        val gateway = Gateway(keys, engine, limiter = RequestRateLimiter.unlimited())
        engine.scheduler.submit(reader, Endpoints.CHAT_COMPLETIONS)
        engine.scheduler.submit(master, Endpoints.CHAT_COMPLETIONS)
        val reply = gateway.dispatch("GET", "/api/jobs", "Bearer ${issued.secret}", null)
        check(reply.status == 200) { reply.body }
        val jobs = JsonParser.parseString(reply.body).asJsonObject.getAsJsonArray("jobs")
        check(jobs.size() == 1) { "Only the caller's own job is listed" }
        val fields = jobs[0].asJsonObject
        check(fields.keySet() == setOf("id", "endpoint", "state", "submittedAt")) { "Unexpected job fields: ${fields.keySet()}" }
        check(!reply.body.contains("sequence") && !reply.body.contains("\"owner\"") && !reply.body.contains("\"client\"") && !reply.body.contains("\"master\""))
        // The engine's worker may already have picked the job up, so the state is any real state, not always QUEUED.
        check(jobs[0].asJsonObject.get("state").asString in JobState.entries.map { it.name }) { "State must be a JobState name" }

        val receipts = AdmissionReceipts(clock = { 0L })
        fun token() = UUID.randomUUID().toString()
        // One client can use its share (the default per-user cap), but not more; another client and the master still get in.
        for (index in 0 until 64) check(receipts.reserve(reader, token(), "/api/jobs") == null) { "Receipt $index must fit the client share" }
        val refused = receipts.reserve(reader, token(), "/api/jobs")
        check(refused?.status == 429 && refused.body.contains("ADMISSION_CAPACITY")) { "Client share must be capped: ${refused?.status}" }
        val other = Identity("other", UUID.randomUUID().toString(), Role.USER, Scopes.user)
        check(receipts.reserve(other, token(), "/api/jobs") == null) { "Another client keeps its own share" }
        val phone = Identity("master", "native-master", Role.MASTER, Scopes.user)
        check(receipts.reserve(phone, token(), "/api/jobs") == null) { "The phone master is not limited by client shares" }
    }
    println("Client exposure checks passed: /api/jobs client fields only, per-client receipt share, master and other clients unaffected")
}
