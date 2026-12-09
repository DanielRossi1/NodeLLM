package nodellm.gateway

import com.google.gson.JsonParser
import nodellm.core.*
import java.io.BufferedReader
import java.util.concurrent.TimeUnit

private val request = """{"model":"test","messages":[{"role":"user","content":"Test"}],"max_tokens":16}"""
private val streaming = request.dropLast(1) + ",\"stream\":true}"
private fun event(reader: BufferedReader): String {
    while (true) {
        val line = reader.readLine() ?: error("Stream ended unexpectedly")
        if (line.startsWith("data: ")) { check(reader.readLine().isEmpty()); return line.removePrefix("data: ") }
    }
}
private fun until(condition: () -> Boolean) {
    val deadline = System.nanoTime() + 5_000_000_000
    while (!condition()) { check(System.nanoTime() < deadline); Thread.sleep(5) }
}

fun main() {
    CompletionFixture().use { fixture ->
        val reply = fixture.request(request)
        check(reply.status == 200 && reply.stream == null)
        val result = JsonParser.parseString(reply.body).asJsonObject
        check(result["object"].asString == "chat.completion" && result["model"].asString == "test")
        val choice = result["choices"].asJsonArray[0].asJsonObject
        check(choice["message"].asJsonObject["content"].asString == "Ciao è 🚀 fine")
        check(choice["finish_reason"].asString == "stop")
        check(result["usage"].asJsonObject["total_tokens"].asInt == 17)
        check(fixture.request(request, "invalid").status == 401)
        check(fixture.request(request, method = "GET").status == 405)
        check(fixture.request(streaming, streaming = false).status == 400)
        val restricted = fixture.keys.issue(fixture.master, Channel.NATIVE, "limited", setOf("inference:submit"))
        check(fixture.request(request, restricted.secret).status == 403)
        check(fixture.request(request.replace("\"test\"", "\"missing\"")).status == 400)
        val invalid = listOf("{}", request.replace("\"user\"", "\"system\""),
            request.replace("16", "1.5"), request.replace("16", "2000000"),
            request.dropLast(1) + ",\"tools\":[]}", request.dropLast(1) + ",\"priority\":100}",
            request.dropLast(1) + ",\"stream\":\"true\"}", request.dropLast(1) + ",\"n\":2}",
            request.dropLast(1) + ",\"max_completion_tokens\":8}", request.dropLast(1) + ",\"temperature\":\"0\"}")
        invalid.forEach { check(fixture.request(it).status == 400) { it } }
        check(fixture.request(request.replace("max_tokens", "max_completion_tokens")).status == 200)
        check(fixture.gateway.dispatch("POST", "/v1/chat/completions", "Bearer ${fixture.key.secret}",
            "application/json", byteArrayOf(0xff.toByte())).status == 400)
    }
    CompletionFixture(finish = FinishReason.LENGTH).use { fixture ->
        val reader = fixture.request(streaming).stream!!.bufferedReader()
        reader.use {
            val first = JsonParser.parseString(event(reader)).asJsonObject
            check(first["object"].asString == "chat.completion.chunk")
            check(first["choices"].asJsonArray[0].asJsonObject["finish_reason"].isJsonNull)
            val frames = mutableListOf<String>()
            while (true) { val value = event(reader); if (value == "[DONE]") break; frames += value }
            check(frames.joinToString("").contains("Ciao"))
            val last = JsonParser.parseString(frames.last()).asJsonObject
            check(last["choices"].asJsonArray[0].asJsonObject["finish_reason"].asString == "length")
        }
    }
    // A repetition stop is incomplete output for Chat Completions clients, never a clean "stop".
    CompletionFixture(finish = FinishReason.REPETITION).use { fixture ->
        val body = JsonParser.parseString(fixture.request(request, streaming = false).body).asJsonObject
        check(body["choices"].asJsonArray[0].asJsonObject["finish_reason"].asString == "length") { body.toString() }
    }
    CompletionFixture(pause = true).use { fixture ->
        val stream = fixture.request(streaming).stream!!
        val reader = stream.bufferedReader()
        val id = JsonParser.parseString(event(reader)).asJsonObject["id"].asString.removePrefix("chatcmpl-")
        check(fixture.entered.await(5, TimeUnit.SECONDS))
        check(event(reader).contains("Ciao")) // Delivered before the backend completes.
        val queued = fixture.engine.submit(fixture.identity, GenerationRequest.parse("""{"prompt":"Queued"}""".toByteArray()))
        reader.close()
        check(fixture.engine.result(fixture.identity, id)?.get("state") == JobState.CANCELLED)
        check(!fixture.engine.idle()) // Slot remains owned by the cancelled worker.
        fixture.release.countDown()
        until { fixture.engine.result(fixture.identity, queued.id)?.get("state") == JobState.COMPLETED }
    }
    CompletionFixture(pause = true).use { fixture ->
        fixture.request(streaming).stream!!.bufferedReader().use { reader ->
            event(reader); check(fixture.entered.await(5, TimeUnit.SECONDS)); event(reader)
            fixture.keys.revoke(fixture.master, Channel.NATIVE, fixture.identity.clientId)
            val rejected = event(reader)
            check(rejected.contains("IDENTITY_REVOKED") && !rejected.contains("Ciao"))
            check(event(reader) == "[DONE]")
        }
    }
    CompletionFixture(pause = true, timeout = 50).use { fixture ->
        val reply = fixture.request(request)
        check(reply.status == 502 && reply.body.contains("timed out"))
        check(!fixture.engine.idle())
        check(fixture.engine.scheduler.list(fixture.identity).single().state == JobState.CANCELLED)
    }
    CompletionFixture(pause = true).use { fixture ->
        val first = fixture.request(streaming).stream!!
        val second = fixture.request(streaming).stream!!
        check(fixture.request(streaming).status == 429)
        check(fixture.engine.scheduler.list(fixture.identity).size == 2)
        first.close(); first.close(); second.close()
        // Double-close cannot over-release admission permits.
        val next = fixture.request(streaming).stream!!
        val another = fixture.request(streaming).stream!!
        check(fixture.request(streaming).status == 429)
        next.close(); another.close()
    }
    println("Completion checks passed: schemas, UTF-8, scopes, usage, SSE, shared queue, disconnect, revocation, timeout")
}
