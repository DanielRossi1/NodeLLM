package nodellm.gateway

import nodellm.core.*
import java.util.concurrent.CopyOnWriteArrayList

private fun refused(text: String?) = runCatching { HandsFreeProtocol.parse(text) }.exceptionOrNull() is IllegalArgumentException

fun main() {
    // Commands.
    check(HandsFreeProtocol.parse("""{"type":"handsfree.start","language":"it","request":{"chat":"c1","tools":["web"]}}""") ==
        HandsFreeCommand.Start("it", """{"chat":"c1","tools":["web"]}"""))
    check(HandsFreeProtocol.parse("""{"type":"handsfree.start","request":{}}""") == HandsFreeCommand.Start(null, "{}"))
    check(HandsFreeProtocol.parse("""{"type":"handsfree.request","request":{"chat":"c2"}}""") == HandsFreeCommand.UpdateRequest("""{"chat":"c2"}"""))
    check(HandsFreeProtocol.parse("""{"type":"handsfree.stop"}""") == HandsFreeCommand.Stop)
    check(HandsFreeProtocol.parse("""{"type":"handsfree.wait","reason":"approval"}""") == HandsFreeCommand.Wait(HandsFreeWaitReason.APPROVAL))
    check(HandsFreeProtocol.parse("""{"type":"handsfree.wait","reason":"question"}""") == HandsFreeCommand.Wait(HandsFreeWaitReason.QUESTION))
    check(HandsFreeProtocol.parse("""{"type":"handsfree.resume"}""") == HandsFreeCommand.Resume)
    for (bad in listOf("""{"type":"handsfree.wait"}""", """{"type":"handsfree.wait","reason":"speech"}""", """{"type":"handsfree.wait","reason":5}""",
        """{"type":"handsfree.wait","reason":{"a":1}}""", "{\"type\":\"handsfree.wait\",\"reason\":\"" + "x".repeat(41_000) + "\"}"))
        check(refused(bad)) { "wait must be refused: ${bad.take(60)}" }
    // Rejections: shape, size, language, messages, depth, unknown type.
    for (bad in listOf(null, "", "[]", "nope", """{"type":"x"}""", """{"type":"handsfree.start"}""", """{"type":"handsfree.start","request":[]}""",
        """{"type":"handsfree.start","request":{"messages":[]}}""", """{"type":"handsfree.start","language":"IT-<","request":{}}""",
        """{"type":"handsfree.start","language":5,"request":{}}""", """{"type":"handsfree.start","request":{"a":"${"x".repeat(33_000)}"}}""",
        "{\"type\":\"handsfree.start\",\"request\":{\"a\":\"" + "y".repeat(41_000) + "\"}}", """{"type":"handsfree.start","request":""" + "[".repeat(100) + "]".repeat(100) + "}"))
        check(refused(bad)) { "must be refused: ${bad?.take(60)}" }

    val waiting = com.google.gson.JsonParser.parseString(HandsFreeProtocol.stateMessage(HandsFreeState.WAITING, null, mapOf("reason" to "question"))).asJsonObject
    check(waiting["state"].asString == "waiting" && waiting["reason"].asString == "question" && !waiting.has("message"))
    // Outgoing messages parse as the contract says; event data is the same JSON as the SSE data line.
    val state = com.google.gson.JsonParser.parseString(HandsFreeProtocol.stateMessage(HandsFreeState.LISTENING, null, mapOf("echoCancellation" to true))).asJsonObject
    check(state["type"].asString == "handsfree.state" && state["state"].asString == "listening" && !state.has("message") && state["echoCancellation"].asBoolean)
    val error = com.google.gson.JsonParser.parseString(HandsFreeProtocol.stateMessage(HandsFreeState.ERROR, "denied", emptyMap())).asJsonObject
    check(error["state"].asString == "error" && error["message"].asString == "denied")
    val event = com.google.gson.JsonParser.parseString(HandsFreeProtocol.eventMessage("transcript", mapOf("text" to "ciao", "durationMs" to 1200L))).asJsonObject
    check(event["type"].asString == "voice.event" && event["event"].asString == "transcript" && event["data"].asJsonObject["text"].asString == "ciao")
    // The level report: its own type and a dBFS number; a non-finite level is never encoded.
    val level = com.google.gson.JsonParser.parseString(HandsFreeProtocol.levelMessage(-42.5)).asJsonObject
    check(level.keySet() == setOf("type", "dbfs") && level["type"].asString == "handsfree.level" && level["dbfs"].asDouble == -42.5) { "$level" }
    check(runCatching { HandsFreeProtocol.levelMessage(Double.NaN) }.isFailure) { "NaN level is refused" }

    // Spoken text: code, URLs, tables and markup are dropped; long sentences are cut.
    val spoken = SpokenText.sentences("# Title\n\nHello **world**. See [the docs](https://x.y/z) and https://a.b.\n```kotlin\nval x = 1\n```\n| a | b |\n- item one\nUse `code` now! Price is 3.5 euro.")
    check(spoken == listOf("Title", "Hello world.", "See the docs and", "item one", "Use now!", "Price is 3.5 euro.")) { "$spoken" }
    check(SpokenText.sentences("  \n```\nonly code\n```").isEmpty() && SpokenText.sentences("!!! ...").isEmpty())
    val long = SpokenText.sentences("word ".repeat(200))
    check(long.size >= 3 && long.all { it.length <= SpokenText.MAXIMUM_SENTENCE })

    // The pump: a started turn goes through STT before the LLM stage, events arrive in order, and cancel is named by stage.
    val master = Identity("master", "native", Role.MASTER, Scopes.user)
    JobEngine(PriorityScheduler(QueuePolicy()), null).use { jobs ->
        val sttEnded = java.util.concurrent.atomic.AtomicBoolean(false)
        val speech = SpeechService(jobs, fakeHolder(FakeSpeech { _, _ -> Thread.sleep(100); Transcription("hello", "en", 800, 100).also { sttEnded.set(true) } }))
        val llmAfterStt = java.util.concurrent.atomic.AtomicBoolean(true)
        val pump = VoiceTurnPump({ audio, language, _, _ ->
            val job = speech.submit(master, audio, language)
            VoiceStart.Started(VoiceTurn("p1", job) { _, _ -> if (!sttEnded.get()) llmAfterStt.set(false)
                object : VoiceAnswerRun { override val id = "r"; override fun cancel() {}; override fun poll() = VoiceAnswerState(true, true, "Answer.") } })
        })
        val names = CopyOnWriteArrayList<String>(); val ended = java.util.concurrent.CountDownLatch(1)
        pump.start(utterance(1f), "en", "{}", null, object : TurnListener { override fun event(event: VoiceEvent) { names += event.name }; override fun ended() { ended.countDown() } })
        check(ended.await(10, java.util.concurrent.TimeUnit.SECONDS)) { "the pump ends" }
        check(names.toList().collapsed() == listOf("start", "transcribing", "transcript", "answering", "answer", "speak", "done") && llmAfterStt.get()) { "pump events: $names" }

        // A refused start becomes a failed event at stage stt, then ends.
        val refusing = VoiceTurnPump({ _, _, _, _ -> VoiceStart.Refused(Reply.error(429, "QUEUE_FULL", "The queue is full. Try again later.")) })
        val failed = CopyOnWriteArrayList<VoiceEvent>(); val done = java.util.concurrent.CountDownLatch(1)
        refusing.start(utterance(1f), null, "{}", null, object : TurnListener { override fun event(event: VoiceEvent) { failed += event }; override fun ended() { done.countDown() } })
        check(done.await(10, java.util.concurrent.TimeUnit.SECONDS) && failed.single().name == "failed" && failed.single().data["stage"] == "stt" && failed.single().data["code"] == "QUEUE_FULL")

        // Cancel while STT runs: cancelled at stage stt, the LLM stage never starts.
        val llmStarted = AtomicStarted()
        val hold = FakeSpeech { _, fake -> fake.hold() }
        val speech2 = SpeechService(jobs, fakeHolder(hold))
        val cancelling = VoiceTurnPump({ audio, language, _, _ ->
            VoiceStart.Started(VoiceTurn("p2", speech2.submit(master, audio, language)) { _, _ -> llmStarted.flag = true; error("must not start") })
        })
        val seen = CopyOnWriteArrayList<VoiceEvent>(); val end = java.util.concurrent.CountDownLatch(1)
        val handle = cancelling.start(utterance(1f), null, "{}", null, object : TurnListener { override fun event(event: VoiceEvent) { seen += event }; override fun ended() { end.countDown() } })
        check(hold.running.await(10, java.util.concurrent.TimeUnit.SECONDS)); handle.cancel()
        check(end.await(10, java.util.concurrent.TimeUnit.SECONDS) && seen.last().name == "cancelled" && seen.last().data["stage"] == "stt" && !llmStarted.flag)

        // An unexpected failure is attributed to the stage the turn reached: before the answer stage it is `stt`, after `answering` it is `llm`.
        for ((breakAt, expected) in listOf("transcribing" to "stt", "answering" to "llm")) {
            val engine = FakeSpeech { _, _ -> Transcription("hello", "en", 800, 5) }
            val service = SpeechService(jobs, fakeHolder(engine))
            val staged = VoiceTurnPump({ audio, language, _, _ ->
                VoiceStart.Started(VoiceTurn("p-$breakAt", service.submit(master, audio, language)) { _, _ ->
                    object : VoiceAnswerRun { override val id = "r"; override fun cancel() {}; override fun poll() = VoiceAnswerState(false, false, "") } }) })
            val events = CopyOnWriteArrayList<VoiceEvent>(); val finished = java.util.concurrent.CountDownLatch(1)
            staged.start(utterance(1f), "en", "{}", null, object : TurnListener {
                override fun event(event: VoiceEvent) { events += event; if (event.name == breakAt) throw IllegalStateException("listener broke") }
                override fun ended() { finished.countDown() } })
            check(finished.await(10, java.util.concurrent.TimeUnit.SECONDS)) { "pump ends after a failure at $breakAt" }
            val failure = events.last { it.name == "failed" }
            check(failure.data["stage"] == expected) { "failure after '$breakAt' is attributed to $expected, got ${failure.data["stage"]}" }
        }
    }
    println("HandsFreeProtocolChecks OK")
}

private class AtomicStarted { @Volatile var flag = false }
