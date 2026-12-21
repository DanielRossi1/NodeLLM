package nodellm.gateway

import com.google.gson.Gson
import com.google.gson.JsonParser
import nodellm.core.*
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

private val plain = """{"model":"fixture","messages":[{"role":"user","content":"hi"}],"max_tokens":64}""".toByteArray()
private fun invoke(router: ChatCompletions, fixture: ConversationFixture, body: ByteArray = plain, api: ChatCompletions.Api = ChatCompletions.Chat) =
    router.handle("POST", fixture.first, "application/json", body, true, api)

private fun admission(json: Boolean) {
    ConversationFixture().use { fixture ->
        var fail = true
        val router = ChatCompletions(fixture.jobs, maximumConnections = 1, personalize = { _, request ->
            if (fail) { fail = false; if (json) JsonParser.parseString("[") else throw IOException("Owned profile read fault") }
            request
        })
        val first = runCatching { invoke(router, fixture).status }
        val second = invoke(router, fixture).status
        val third = invoke(router, fixture).status
        println(Gson().toJson(mapOf("case" to if (json) "admission-json" else "admission-io",
            "firstStatus" to first.getOrNull(), "firstException" to first.exceptionOrNull()?.javaClass?.name,
            "recoveredStatuses" to listOf(second, third))))
        check(first.getOrNull() == 503 && second == 200 && third == 200)
        check(fixture.turns.size == 2)
    }
}

private fun formatter(kind: String) {
    ConversationFixture().use { fixture ->
        val gate = CountDownLatch(1)
        fixture.answer = { _, _ -> check(gate.await(GATE_SECONDS, TimeUnit.SECONDS)); "42" }
        var fail = true
        val delegate = when (kind) { "messages" -> ChatCompletions.Messages; "responses" -> ChatCompletions.Responses; else -> ChatCompletions.Chat }
        val api = object : ChatCompletions.Api by delegate {
            override fun stream(request: CompletionRequest): SseFormat {
                if (fail) {
                    fail = false
                    awaitConversationCheck { fixture.turns.size == 1 }
                    throw IOException("Owned stream formatter fault")
                }
                return delegate.stream(request)
            }
        }
        val body = when (kind) {
            "responses" -> """{"model":"fixture","input":"hi","stream":true,"max_output_tokens":64}"""
            else -> """{"model":"fixture","messages":[{"role":"user","content":"hi"}],"max_tokens":64,"stream":true}"""
        }.toByteArray()
        val router = ChatCompletions(fixture.jobs, maximumConnections = 1)
        try {
            val first = runCatching { invoke(router, fixture, body, api).status }
            val jobs = fixture.jobs.adminJobs(fixture.master, Channel.NATIVE)
            val state = jobs.single()["state"]
            gate.countDown()
            val recovered = invoke(router, fixture, body, api)
            recovered.stream?.let(::drainLikeServer)
            println(Gson().toJson(mapOf("case" to "formatter-$kind", "firstStatus" to first.getOrNull(),
                "firstException" to first.exceptionOrNull()?.javaClass?.name, "ownJobState" to state, "recoveredStatus" to recovered.status)))
            check(first.getOrNull() == 503 && state == JobState.CANCELLED && recovered.status == 200)
        } finally { gate.countDown() }
    }
}

private fun streamOwnership() {
    ConversationFixture().use { fixture ->
        val gate = CountDownLatch(1)
        fixture.answer = { _, _ -> check(gate.await(GATE_SECONDS, TimeUnit.SECONDS)); "42" }
        val router = ChatCompletions(fixture.jobs, maximumConnections = 1)
        val body = """{"model":"fixture","messages":[{"role":"user","content":"hi"}],"stream":true,"max_tokens":64}""".toByteArray()
        try {
            val stream = invoke(router, fixture, body)
            check(stream.status == 200 && stream.stream != null)
            check(invoke(router, fixture, body).status == 429) { "Stream handoff released a live slot" }
            gate.countDown()
            // The server reads to end of stream and never closes; the slot must come back exactly once.
            check(drainLikeServer(stream.stream!!) > 0)
            val next = invoke(router, fixture, body)
            check(next.status == 200 && invoke(router, fixture, body).status == 429) { "End of stream did not release exactly one slot" }
            drainLikeServer(next.stream!!)
            next.stream!!.close()
            check(invoke(router, fixture, body).status == 200 && invoke(router, fixture, body).status == 429) { "Close after end released a second slot" }
        } finally { gate.countDown() }
    }
    println("Stream ownership retained until end of stream; a later close releases nothing twice")
}

private fun masterReservation() {
    ConversationFixture().use { fixture ->
        val gate = CountDownLatch(1)
        fixture.answer = { _, _ -> check(gate.await(GATE_SECONDS, TimeUnit.SECONDS)); "42" }
        val router = ChatCompletions(fixture.jobs, maximumConnections = 1)
        val body = """{"model":"fixture","messages":[{"role":"user","content":"hi"}],"stream":true,"max_tokens":64}""".toByteArray()
        try {
            val client = invoke(router, fixture, body)
            check(client.status == 200 && client.stream != null) { "client took the only slot" }
            val masterReply = router.handle("POST", fixture.master, "application/json", body, true, ChatCompletions.Chat)
            check(masterReply.status == 200) { "master is not refused by client completion connections: ${masterReply.status}" }
            gate.countDown()
            drainLikeServer(client.stream!!)
            drainLikeServer(masterReply.stream!!)
            val next = invoke(router, fixture, body)
            check(next.status == 200 && invoke(router, fixture, body).status == 429) { "master stream released no extra permit" }
            drainLikeServer(next.stream!!)
            next.stream!!.close()
            check(invoke(router, fixture, body).status == 200) { "client slot is back after all streams end" }
        } finally { gate.countDown() }
    }
    println("Master completion bypasses the client connection slot without stealing its permit")
}

fun main(args: Array<String>) {
    when (val mode = args.singleOrNull()) {
        "admission-io" -> admission(false)
        "admission-json" -> admission(true)
        "chat", "messages", "responses" -> formatter(mode)
        "ownership" -> streamOwnership()
        "master" -> masterReservation()
        else -> { admission(false); admission(true); listOf("chat", "messages", "responses").forEach(::formatter); streamOwnership(); masterReservation() }
    }
    println("Completion slot checks passed: same-router recovery, owned setup cancellation and stream end released once")
}
