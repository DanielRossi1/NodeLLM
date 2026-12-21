package nodellm.gateway

import com.google.gson.JsonParser
import nodellm.core.*

/** `POST /v1/audio/speech`: scope, availability, request validation, the WAV reply with its disclosure headers, capabilities and priority. */
fun main() {
    val master = Identity("master", "native", Role.MASTER, Scopes.user)
    val keys = KeyRegistry()
    val client = keys.issue(master, Channel.NATIVE, "client", Scopes.user).secret
    val noScope = keys.issue(master, Channel.NATIVE, "reader", setOf("jobs:read")).secret
    val masterSecret = keys.issue(master, Channel.NATIVE, "master-key", Scopes.user).secret
    fun json(reply: Reply) = JsonParser.parseString(reply.body).asJsonObject

    JobEngine(PriorityScheduler(QueuePolicy()), null).use { jobs ->
        val engine = FakeTts(chunks = 2, chunkSize = 4410, rate = 44_100)
        val service = TtsService(jobs, fakeTtsHolder(engine))
        val gateway = Gateway(keys, jobs, tts = service)
        fun post(body: String, secret: String = client) = gateway.dispatch("POST", "/v1/audio/speech", "Bearer $secret", "application/json", body.toByteArray())

        // A WAV reply: header, size, type and the machine-generated disclosure.
        val ok = post("""{"model":"tts-1","input":"Buongiorno a tutti.","voice":"M2","speed":1.2}""")
        check(ok.status == 200 && ok.bytes != null && ok.body.isEmpty()) { "audio reply: ${ok.status} ${ok.body}" }
        check(ok.headers["Content-Type"] == "audio/wav" && ok.headers["X-Synthetic-Audio"] == "true" && ok.headers["X-Sample-Rate"] == "44100" && ok.headers["X-Audio-Duration-Ms"] == "200")
        val wav = WavDecoder.decode(ok.bytes!!)
        check(wav.sampleRate == 44_100 && wav.samples.size == 8820 && kotlin.math.abs(wav.samples[0] - 0.1f) < 1e-3f && kotlin.math.abs(wav.samples[8819] - 0.2f) < 1e-3f) { "both chunks, in order" }
        check(engine.calls.last() == TtsCall("Buongiorno a tutti.", 6, 1.2f, "it")) { "voice M2 is number 6, language defaults to the package's: ${engine.calls.last()}" }

        // Raw PCM and defaults: no voice means the master's selection.
        val pcm = post("""{"input":"ciao","response_format":"pcm"}""")
        check(pcm.status == 200 && pcm.headers["Content-Type"] == "audio/pcm" && pcm.bytes!!.size == 17_640 && pcm.headers["X-Synthetic-Audio"] == "true")
        check(engine.calls.last().voice == 0 && engine.calls.last().speed == 1.0f)
        check(post("""{"input":"ciao","voice":"3"}""").status == 200 && engine.calls.last().voice == 3)
        check(post("""{"input":"ciao","voice":"default"}""").status == 200 && engine.calls.last().voice == 0)
        check(post("""{"input":"hello","language":"EN"}""").status == 200 && engine.calls.last().language == "en")
        check(post("""{"input":"hola"}""", masterSecret).status == 200)

        // Refusals: nothing reaches the engine.
        val before = engine.calls.size
        fun refused(body: String, status: Int, code: String) { val reply = post(body); check(reply.status == status && json(reply)["code"].asString == code) { "$body -> ${reply.status} ${reply.body}" } }
        refused("""{"input":"x","response_format":"mp3"}""", 400, "UNSUPPORTED_RESPONSE_FORMAT")
        refused("""{"input":"x","voice":"alloy"}""", 400, "INVALID_REQUEST")
        refused("""{"input":"x","speed":2}""", 400, "INVALID_REQUEST")
        refused("""{"input":"x","speed":"fast"}""", 400, "INVALID_REQUEST")
        refused("""{"input":"x","language":"zz"}""", 400, "INVALID_REQUEST")
        refused("""{"input":""}""", 400, "INVALID_REQUEST")
        refused("""{"voice":"F1"}""", 400, "INVALID_REQUEST")
        refused("""{"input":"x","unknown":1}""", 400, "INVALID_REQUEST")
        refused("""{"input":"x","model":"other-voice"}""", 400, "MODEL_UNAVAILABLE")
        refused("""{"input":${"\"" + "x".repeat(TtsLimits.MAX_CHARS + 1) + "\""}}""", 400, "INVALID_REQUEST")
        refused("not json", 400, "INVALID_REQUEST")
        check(post("""{"input":"x"}""", noScope).let { it.status == 403 && json(it)["code"].asString == "SCOPE_REQUIRED" })
        check(gateway.dispatch("GET", "/v1/audio/speech", "Bearer $client", null).status == 405)
        check(gateway.dispatch("POST", "/v1/audio/speech", null, "application/json", "{}".toByteArray()).status == 401)
        check(engine.calls.size == before) { "refused requests never reached the engine" }

        // Capabilities: the voice model, languages and voices; no paths.
        val caps = json(gateway.dispatch("GET", "/api/capabilities", "Bearer $client", null))["textToSpeech"].asJsonObject
        check(caps["available"].asBoolean && caps["code"].isJsonNull && caps["model"].asString == "Supertonic 3 (int8)" && caps["voices"].asJsonArray.size() == 10 && caps["languages"].asJsonArray.first().asString == "it")
        check(!caps.has("engineError") && !caps.toString().contains("/voice"))
    }

    // Unavailable states: no voice model installed, engine library missing, and no engine at all on this runtime.
    JobEngine(PriorityScheduler(QueuePolicy()), null).use { jobs ->
        val none = Gateway(keys, jobs, tts = TtsService(jobs, fakeTtsHolder(FakeTts(), present = { false })))
        val reply = none.dispatch("POST", "/v1/audio/speech", "Bearer $client", "application/json", """{"input":"x"}""".toByteArray())
        check(reply.status == 503 && json(reply)["code"].asString == "TTS_UNAVAILABLE" && json(reply)["message"].asString == TtsEngineHolder.NO_MODEL)
        check(json(none.dispatch("GET", "/api/capabilities", "Bearer $client", null))["textToSpeech"].asJsonObject["code"].asString == "NO_MODEL")
        val missing = Gateway(keys, jobs, tts = TtsService(jobs, fakeTtsHolder(FakeTts(), library = { "the library did not load" })))
        check(json(missing.dispatch("GET", "/api/capabilities", "Bearer $client", null))["textToSpeech"].asJsonObject["code"].asString == "ENGINE_UNAVAILABLE")
        val bare = Gateway(keys, jobs)
        check(bare.dispatch("POST", "/v1/audio/speech", "Bearer $client", "application/json", """{"input":"x"}""".toByteArray()).status == 503)
        check(json(bare.dispatch("GET", "/api/capabilities", "Bearer $client", null))["textToSpeech"].asJsonObject["available"].asBoolean == false)
    }
    println("SpeechSynthesisRouteChecks passed")
}
