package nodellm.gateway

import nodellm.core.*
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Stream lifecycle through the real handoff: consumers read to end of stream and never call close(), as NanoHTTPD does. */
private val streamBodies = mapOf(
    ChatCompletions.Chat to """{"model":"fixture","messages":[{"role":"user","content":"hi"}],"max_tokens":64,"stream":true}""",
    ChatCompletions.Messages to """{"model":"fixture","messages":[{"role":"user","content":"hi"}],"max_tokens":64,"stream":true}""",
    ChatCompletions.Responses to """{"model":"fixture","input":"hi","stream":true,"max_output_tokens":64}""",
)

internal fun post(router: ChatCompletions, fixture: ConversationFixture, api: ChatCompletions.Api): Reply =
    router.handle("POST", fixture.first, "application/json", streamBodies.getValue(api).toByteArray(), true, api)

/**
 * The job turns CANCELLED inside the cancel call, and the connection slot is freed right after it returns. A request
 * sent in that gap can see 429 for microseconds, so admission is awaited with a bounded deadline. A 429 holds nothing.
 */
private fun awaitAdmission(attempt: () -> Reply): Reply {
    val deadline = System.nanoTime() + 5_000_000_000L
    while (true) {
        val reply = attempt()
        if (reply.status != 429 || System.nanoTime() >= deadline) return reply
        Thread.sleep(5)
    }
}

/** Reads until end of stream the way the server's chunked writer does; returns the bytes written. */
internal fun drainLikeServer(stream: InputStream): Int {
    val buffer = ByteArray(512)
    var total = 0
    while (true) {
        val count = stream.read(buffer)
        if (count < 0) return total
        total += count
    }
}

private fun endOfStreamReleasesSlot(api: ChatCompletions.Api, name: String) {
    ConversationFixture().use { fixture ->
        val router = ChatCompletions(fixture.jobs, maximumConnections = 2)
        repeat(2) {
            val reply = post(router, fixture, api)
            check(reply.status == 200 && reply.stream != null) { "$name: stream not admitted, HTTP ${reply.status}" }
            check(drainLikeServer(reply.stream!!) > 0) { "$name: empty stream" }
        }
        val third = post(router, fixture, api)
        check(third.status == 200) { "$name: completed streams kept their slots, HTTP ${third.status}" }
        third.stream?.let(::drainLikeServer)
    }
    println("$name: N+1 streams read to end of stream without close(), last one admitted")
}

/** A client that stops reading mid-generation: the job is cancelled, its slot freed, and the next request is admitted. */
private fun abandonedStreamCancelsJob(api: ChatCompletions.Api, name: String) {
    ConversationFixture().use { fixture ->
        val gate = CountDownLatch(1)
        fixture.answer = { _, _ -> check(gate.await(GATE_SECONDS, TimeUnit.SECONDS)); "42" }
        val router = ChatCompletions(fixture.jobs, maximumConnections = 1, streamIdleMillis = 150)
        try {
            val reply = post(router, fixture, api)
            check(reply.status == 200) { "$name: first stream not admitted" }
            check(reply.stream!!.read(ByteArray(64)) > 0) { "$name: start frame missing" }
            awaitConversationCheck { jobState(fixture) == JobState.CANCELLED }
            gate.countDown()
            val next = awaitAdmission { post(router, fixture, api) }
            check(next.status == 200) { "$name: abandoned stream kept its slot, HTTP ${next.status}" }
            drainLikeServer(next.stream!!)
        } finally { gate.countDown() }
    }
    println("$name: abandoned stream cancelled its job and released the slot")
}

/** A reader blocked on a slow generation is waiting, not gone: idle time must not cancel the job. */
private fun waitingReaderKeepsJob(api: ChatCompletions.Api, name: String) {
    ConversationFixture().use { fixture ->
        val gate = CountDownLatch(1)
        fixture.answer = { _, _ -> check(gate.await(GATE_SECONDS, TimeUnit.SECONDS)); "42" }
        val router = ChatCompletions(fixture.jobs, maximumConnections = 1, streamIdleMillis = 100)
        val reply = post(router, fixture, api)
        check(reply.status == 200)
        var written = -1
        val reader = Thread { written = drainLikeServer(reply.stream!!) }.apply { start() }
        try {
            // Queued-to-running is not the property under test: wait for generation, then hold it over several idle periods.
            awaitConversationCheck { jobState(fixture) == JobState.RUNNING }
            Thread.sleep(500)
            check(jobState(fixture) == JobState.RUNNING) { "$name: waiting reader was treated as abandoned" }
        } finally { gate.countDown() }
        reader.join(5_000)
        check(!reader.isAlive && written > 0) { "$name: stream did not finish after generation" }
        val after = post(router, fixture, api)
        check(after.status == 200) { "$name: finished stream kept its slot" }
        drainLikeServer(after.stream!!)
    }
    println("$name: a reader blocked on generation keeps the job running")
}

/** Closing after end of stream is a no-op: the slot is released once, never twice. */
private fun closeAfterEndReleasesOnce() {
    ConversationFixture().use { fixture ->
        val router = ChatCompletions(fixture.jobs, maximumConnections = 1)
        val first = post(router, fixture, ChatCompletions.Chat)
        drainLikeServer(first.stream!!)
        first.stream!!.close()
        val second = post(router, fixture, ChatCompletions.Chat)
        check(second.status == 200 && post(router, fixture, ChatCompletions.Chat).status == 429) { "Close after end released a second slot" }
        drainLikeServer(second.stream!!)
    }
    println("Close after end of stream releases the slot exactly once")
}

private fun jobState(fixture: ConversationFixture): Any? = fixture.jobs.adminJobs(fixture.master, Channel.NATIVE).single()["state"]

fun main(args: Array<String>) {
    when (args.singleOrNull()) {
        "eof" -> listOf(ChatCompletions.Chat to "chat", ChatCompletions.Messages to "messages", ChatCompletions.Responses to "responses")
            .forEach { (api, name) -> endOfStreamReleasesSlot(api, name) }
        "abandon" -> listOf(ChatCompletions.Chat to "chat", ChatCompletions.Messages to "messages", ChatCompletions.Responses to "responses")
            .forEach { (api, name) -> abandonedStreamCancelsJob(api, name) }
        "waiting" -> waitingReaderKeepsJob(ChatCompletions.Chat, "chat")
        "close-once" -> closeAfterEndReleasesOnce()
        else -> {
            listOf(ChatCompletions.Chat to "chat", ChatCompletions.Messages to "messages", ChatCompletions.Responses to "responses").forEach { (api, name) ->
                endOfStreamReleasesSlot(api, name); abandonedStreamCancelsJob(api, name)
            }
            waitingReaderKeepsJob(ChatCompletions.Chat, "chat")
            closeAfterEndReleasesOnce()
        }
    }
    println("Completion stream checks passed: end of stream, abandonment, waiting reader and single release")
}
