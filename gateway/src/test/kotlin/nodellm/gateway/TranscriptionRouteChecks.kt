package nodellm.gateway

import com.google.gson.JsonParser
import nodellm.core.*
import java.util.concurrent.TimeUnit
import java.io.File
import java.io.InputStream
import java.util.concurrent.CopyOnWriteArrayList

private fun refused(action: () -> Any?): Throwable? = runCatching { action() }.exceptionOrNull()

private fun decoding() {
    val mono = WavDecoder.decode(wavBytes(listOf(0f, 0.5f, -0.5f, 1f), rate = 16_000))
    check(mono.sampleRate == 16_000 && mono.samples.size == 4 && kotlin.math.abs(mono.samples[1] - 0.5f) < 1e-3f)
    val stereo = WavDecoder.decode(wavBytes(listOf(1f, -1f, 0.5f, 0.5f), channels = 2, rate = 48_000))
    check(stereo.samples.size == 2 && stereo.sampleRate == 48_000 && kotlin.math.abs(stereo.samples[0]) < 1e-3f && kotlin.math.abs(stereo.samples[1] - 0.5f) < 1e-3f) { "channels are averaged to mono" }
    check(WavDecoder.decode(wavBytes(listOf(0.25f, -0.25f), float = true)).samples.let { kotlin.math.abs(it[0] - 0.25f) < 1e-6f })
    check(WavDecoder.decode(wavBytes(listOf(0.25f, -0.25f), bits = 24)).samples.let { kotlin.math.abs(it[1] + 0.25f) < 1e-3f })
    // A streaming writer may claim more data than it wrote.
    check(WavDecoder.decode(wavBytes(listOf(0.1f, 0.2f, 0.3f), dataSize = 1_000_000)).samples.size == 3)
    // Container offsets inside a larger body (multipart): decode only [start, end).
    val inner = wavBytes(listOf(0.5f, 0.5f)); val padded = ByteArray(5) + inner + ByteArray(7)
    check(WavDecoder.decode(padded, 5, 5 + inner.size).samples.size == 2)

    fun unsupported(bytes: ByteArray) = (refused { WavDecoder.decode(bytes) } as? AudioRejected)?.takeIf { it.unsupported }
    check(unsupported("ID3\u0003\u0000\u0000\u0000\u0000\u0000\u0000mp3 frames".toByteArray()) != null) { "MP3 is an unsupported container" }
    check(unsupported("OggS".toByteArray() + ByteArray(40)) != null && unsupported("fLaC".toByteArray() + ByteArray(40)) != null && unsupported(ByteArray(0)) != null)
    check(unsupported(wavBytes(listOf(0f), bits = 8)) != null) { "8-bit PCM is unsupported" }
    check(unsupported(wavBytes(listOf(0f), channels = 0)) != null && unsupported(wavBytes(listOf(0f), rate = 4_000)) != null)
    check(unsupported(wavBytes(listOf(0f))) == null)
    check(refused { WavDecoder.decode(wavBytes(emptyList())) }.let { it is AudioRejected && !it.unsupported }) { "an empty recording is invalid, not unsupported" }
    val tooLong = wavBytes(listOf(0f), rate = 8_000, dataSize = 2 * 8_000 * (AudioLimits.MAXIMUM_SECONDS + 1)) + ByteArray(2 * 8_000 * (AudioLimits.MAXIMUM_SECONDS + 1))
    check(refused { WavDecoder.decode(tooLong) }.let { it is AudioRejected && !it.unsupported && "longer" in it.message!! }) { "audio over the duration cap is refused" }
}

private fun multipartParsing() {
    val binary = byteArrayOf(0, 13, 10, 13, 10, 45, 45, 120, -1, 13, 10)
    val body = multipart("XyZ-1", Triple("file", "a.wav", binary), Triple("language", null, "it".toByteArray()))
    val parts = MultipartForm.parse("multipart/form-data; boundary=XyZ-1", body)
    check(parts.map { it.name } == listOf("file", "language") && parts[0].filename == "a.wav" && parts[1].text() == "it")
    check(parts[0].bytes.copyOfRange(parts[0].start, parts[0].end).contentEquals(binary)) { "binary content with CRLF and dashes survives" }
    check(MultipartForm.parse("multipart/form-data; boundary=\"XyZ-1\"", body).size == 2)
    check(refused { MultipartForm.parse("multipart/form-data", body) } is IllegalArgumentException)
    check(refused { MultipartForm.parse("application/json", body) } is IllegalArgumentException)
    check(refused { MultipartForm.parse("multipart/form-data; boundary=XyZ-1", body.copyOf(body.size - 12)) } is IllegalArgumentException) { "a missing closing boundary is refused" }
    check(refused { MultipartForm.parse("multipart/form-data; boundary=nope", body) } is IllegalArgumentException)
    val many = multipart("b", *(0..MultipartForm.MAXIMUM_PARTS).map { Triple("f$it", null, byteArrayOf(1)) }.toTypedArray())
    check(refused { MultipartForm.parse("multipart/form-data; boundary=b", many) } is IllegalArgumentException) { "part count is bounded" }
    // Horspool search: content that repeats long prefixes of the delimiter, and a delimiter that sits at the very end of the content.
    val delimiter = "\r\n--edgX".toByteArray()
    val tricky = ByteArray(5000) { delimiter[it % delimiter.size] }.also { it[it.size - 1] = 'x'.code.toByte() }
    val edge = MultipartForm.parse("multipart/form-data; boundary=edge", multipart("edge", Triple("file", "a.wav", tricky), Triple("x", null, "1".toByteArray())))
    check(edge.size == 2 && edge[0].bytes.copyOfRange(edge[0].start, edge[0].end).contentEquals(tricky)) { "near-delimiter content is kept whole" }
    // Part headers without a terminator are not scanned past their limit: a 3 MB body of header bytes is refused quickly.
    val head = "--h\r\nContent-Disposition: form-data; name=\"file\"\r\nX: ".toByteArray() + ByteArray(3_000_000) { 'a'.code.toByte() }
    val started = System.nanoTime()
    check(refused { MultipartForm.parse("multipart/form-data; boundary=h", head) } is IllegalArgumentException) { "unterminated part headers are refused" }
    check((System.nanoTime() - started) / 1_000_000 < 500) { "the header scan is bounded" }
}

private fun readEvents(stream: InputStream): List<Pair<String, String>> {
    val text = String(stream.readAllBytes())
    return text.split("\n\n").filter { it.startsWith("event: ") }.map { it.lineSequence().first().removePrefix("event: ") to it.lineSequence().first { l -> l.startsWith("data: ") }.removePrefix("data: ") }
}

/** The caller's own speech language applies only when the request omits `language`; an explicit value is used as sent. */
private fun profileLanguageDefault(f: ConversationFixture) {
    val stt = FakeSpeech()
    val workspace = UserWorkspace()
    workspace.updateProfile(f.first.userId, JsonInput.objectFrom("""{"speechLanguage":"fr"}""".toByteArray()))
    var multilingual = true
    val activeModel = object : ActiveSpeechModel {
        override fun current() = ActiveSpeechModelRef("fake", "/models/ggml-fake.bin", "Fake", multilingual)
    }
    val gateway = Gateway(f.keys, f.jobs, speech = SpeechService(f.jobs, fakeHolder(stt)), workspace = workspace, limiter = RequestRateLimiter.unlimited(),
        activeSpeech = activeModel)
    val type = "multipart/form-data; boundary=lang"
    fun post(bearer: String, vararg fields: Pair<String, String>) = gateway.dispatch("POST", AudioPaths.TRANSCRIPTIONS, "Bearer $bearer", type,
        multipart("lang", *(listOf(Triple("file", "a.wav", wavBytes(listOf(0.1f, 0.2f, 0.3f)))) + fields.map { Triple(it.first, null, it.second.toByteArray()) }).toTypedArray()))
    val owner = f.key.secret
    check(post(owner).status == 200 && stt.languages.last() == "fr") { "an omitted language uses the profile: ${stt.languages}" }
    check(post(owner, "language" to "").status == 200 && stt.languages.last() == "fr") { "a blank language counts as omitted" }
    check(post(owner, "language" to "  ").status == 200 && stt.languages.last() == "fr") { "a whitespace language counts as omitted" }
    check(post(owner, "language" to "auto").status == 200 && stt.languages.last() == null) { "auto is an explicit request for detection" }
    check(post(owner, "language" to "AUTO").status == 200 && stt.languages.last() == null) { "auto is case insensitive" }
    check(post(owner, "language" to "it").status == 200 && stt.languages.last() == "it") { "an explicit language wins over the profile" }
    check(post(f.otherKey.secret).status == 200 && stt.languages.last() == null) { "another user without a preference is not affected" }

    // The wire format is checked before the model is consulted: documented codes only, whatever the model.
    check(post(owner, "language" to "not-a-code").let { it.status == 400 && "two or three letter code" in it.body }) { "a malformed code is refused" }
    check(post(owner, "language" to "it-IT").status == 400) { "a regional tag is refused on this route, as documented" }
    check(post(owner, "language" to "xx").let { it.status == 400 && JsonParser.parseString(it.body).asJsonObject.get("code").asString == "INVALID_LANGUAGE" && "auto" in it.body }) { "a well-formed code the engine does not know is INVALID_LANGUAGE" }
    check(post(owner, "language" to "ja").status == 200 && stt.languages.last() == "ja") { "a language whisper decodes is accepted even though the UI does not offer it" }
    check(post(owner, "language" to "de").status == 200) { "a supported code passes" }

    // An English-only model ignores a language on this route too, as on microphone_transcribe and dictation.
    multilingual = false
    check(post(owner, "language" to "it").status == 200 && stt.languages.last() == null) { "an explicit language is ignored by an English-only model" }
    check(post(owner).status == 200 && stt.languages.last() == null) { "the profile is ignored by an English-only model" }
    check(post(owner, "language" to "not-a-code").status == 400) { "a malformed code is still refused for an English-only model" }
    multilingual = true

    workspace.updateProfile(f.first.userId, JsonInput.objectFrom("""{"speechLanguage":""}""".toByteArray()))
    check(post(owner).status == 200 && stt.languages.last() == null) { "Automatic in the profile sends no language" }
}

fun main() {
    decoding(); multipartParsing()
    val folder = java.nio.file.Files.createTempDirectory("speech-routes").toFile()
    ConversationFixture().use { f ->
        val stt = FakeSpeech()
        var modelPath: String? = "/models/ggml-fake.bin"
        val holder = SpeechEngineHolder({ null }, { modelPath }, { true }, { stt })
        val service = SpeechService(f.jobs, holder)
        val gateway = Gateway(f.keys, f.jobs, tools = f.broker, conversations = f.conversations, speech = service, limiter = RequestRateLimiter.unlimited())
        val bearer = "Bearer ${f.key.secret}"
        val boundary = "----nodellm"
        val type = "multipart/form-data; boundary=$boundary"
        val audio = wavBytes(listOf(0.1f, 0.2f, 0.3f))
        fun post(vararg fields: Pair<String, String>, auth: String? = bearer, file: ByteArray? = audio, path: String = AudioPaths.TRANSCRIPTIONS, contentType: String = type, streaming: Boolean = true) =
            gateway.dispatch("POST", path, auth, contentType, multipart(boundary, *(listOfNotNull(file?.let { Triple("file", "speech.wav", it) }) + fields.map { Triple(it.first, null, it.second.toByteArray()) }).toTypedArray()), streaming)
        fun code(reply: Reply) = JsonParser.parseString(reply.body).asJsonObject.get("code")?.asString

        check(post(auth = null).status == 401) { "no key" }
        check(post(auth = "Bearer wrong").status == 401)
        val readOnly = f.keys.issue(f.master, Channel.NATIVE, "reader", setOf("jobs:read"))
        check(post(auth = "Bearer ${readOnly.secret}").status == 403)
        check(gateway.dispatch("POST", AudioPaths.TRANSCRIPTIONS, bearer, "application/json", "{}".toByteArray()).let { it.status == 415 && code(it) == "MULTIPART_REQUIRED" })
        check(gateway.dispatch("GET", AudioPaths.TRANSCRIPTIONS, bearer, null).status == 405)
        val unsupported = gateway.dispatch("POST", AudioPaths.TRANSCRIPTIONS, bearer, type, multipart(boundary, Triple("file", "a.mp3", "ID3\u0003 not wav".toByteArray())))
        check(unsupported.status == 415 && code(unsupported) == "UNSUPPORTED_AUDIO_FORMAT" && "WAV" in unsupported.body) { "415 names the supported formats: ${unsupported.body}" }
        check(post(file = null).status == 400 && post("surprise" to "1").let { it.status == 400 && "Supported fields" in it.body })
        check(post("language" to "not-a-code").status == 400 && post("response_format" to "srt").let { it.status == 400 && code(it) == "UNSUPPORTED_RESPONSE_FORMAT" })
        check(post("model" to "some-other-model").let { it.status == 400 && code(it) == "MODEL_UNAVAILABLE" })
        check(post(file = wavBytes(emptyList())).status == 400)

        // Warm-up: same authentication and scope as transcribing; answers 202 at once and never queues a job.
        check(gateway.dispatch("POST", AudioPaths.WARM, null, null).status == 401) { "warm needs a key" }
        check(gateway.dispatch("POST", AudioPaths.WARM, "Bearer ${readOnly.secret}", null).let { it.status == 403 && code(it) == "SCOPE_REQUIRED" }) { "a key that cannot transcribe cannot warm" }
        check(gateway.dispatch("GET", AudioPaths.WARM, bearer, null).status == 405)
        val warmed = gateway.dispatch("POST", AudioPaths.WARM, bearer, null)
        check(warmed.status == 202 && JsonParser.parseString(warmed.body).asJsonObject.get("status").asString == "warming") { "first warm starts: ${warmed.body}" }
        waitFor("warm-up loaded the engine") { holder.residency().loaded }
        check(f.jobs.scheduler.list(f.first).none { it.endpoint == Endpoints.AUDIO_TRANSCRIPTIONS }) { "a warm-up is not a queued job" }
        waitFor("warm-up settled") { JsonParser.parseString(gateway.dispatch("POST", AudioPaths.WARM, bearer, null).body).asJsonObject.get("status").asString == "ready" }
        modelPath = null
        check(gateway.dispatch("POST", AudioPaths.WARM, bearer, null).let { it.status == 503 && code(it) == "SPEECH_UNAVAILABLE" }) { "no speech model: the usual unavailable answer" }
        modelPath = "/models/ggml-fake.bin"

        val ok = post("model" to "whisper-1", "language" to "en")
        check(ok.status == 200 && JsonParser.parseString(ok.body).asJsonObject.get("text").asString == "hello world") { "json: ${ok.body}" }
        check(post("model" to "fake").status == 200 && post().status == 200) { "the configured model id and an omitted model are accepted" }
        val text = post("response_format" to "text")
        check(text.status == 200 && text.body == "hello world" && text.headers["Content-Type"]?.startsWith("text/plain") == true)
        val verbose = JsonParser.parseString(post("response_format" to "verbose_json").body).asJsonObject
        check(verbose.get("task").asString == "transcribe" && verbose.get("language").asString == "en" && verbose.get("duration").asDouble == 0.1 && verbose.get("text").asString == "hello world")

        // The caps shared by both HTTP adapters.
        check(RequestBodyLimits.maximumBytes("POST", AudioPaths.TRANSCRIPTIONS, "audio/wav") == AudioLimits.BODY_BYTES && RequestBodyLimits.maximumBytes("POST", AudioPaths.VOICE_TURN, "application/json") == AudioLimits.BODY_BYTES)
        check(RequestBodyLimits.maximumBytes("POST", "/v1/chat/completions", "application/json") == RequestBodyLimits.DEFAULT_BYTES)
        check(gateway.dispatch("GET", "/api/capabilities", bearer, null).body.let { JsonParser.parseString(it).asJsonObject.getAsJsonObject("speechToText").get("available").asBoolean })

        // A job in the queue is visible to its owner's job list with the speech endpoint.
        check(gateway.dispatch("GET", "/api/jobs", bearer, null).body.contains(Endpoints.AUDIO_TRANSCRIPTIONS))

        profileLanguageDefault(f)

        // Master through the native channel: same route.
        check(gateway.nativeDispatch(f.master, "POST", AudioPaths.TRANSCRIPTIONS, type, multipart(boundary, Triple("file", "a.wav", audio))).status == 200)

        // A key holds at most two blocking audio calls: the third is refused with 429 and Retry-After before it takes a worker.
        // The per-user queue limit (four outstanding) still applies to speech jobs submitted by any other path.
        run {
            val blocker = Blocker(f.jobs, f.other)
            val replies = CopyOnWriteArrayList<Reply>()
            val threads = (1..TranscriptionRoutes.AUDIO_CALLS_PER_KEY).map { Thread { replies += post() }.apply { start() } }
            waitFor("two queued transcriptions") { f.jobs.scheduler.list(f.first).count { it.endpoint == Endpoints.AUDIO_TRANSCRIPTIONS && it.state == JobState.QUEUED } == 2 }
            check(post().let { it.status == 429 && code(it) == "AUDIO_CONCURRENCY_LIMIT" && it.headers["Retry-After"] != null }) { "per-key audio concurrency is bounded" }
            repeat(2) { f.jobs.submitNative(f.first, Endpoints.AUDIO_TRANSCRIPTIONS, NativeWork({ true })) }
            check(runCatching { f.jobs.submitNative(f.first, Endpoints.AUDIO_TRANSCRIPTIONS, NativeWork({ true })) }.exceptionOrNull() is QueueFull) { "per-user queue limit applies to speech jobs" }
            blocker.release(); threads.forEach { it.join(20_000) }
            check(replies.size == 2 && replies.all { it.status == 200 })
        }

        // Voice turn end to end: STT job, then the conversation run with the transcript as the user message, then the speak event.
        val turn = post("request" to """{"model":"fixture"}""", path = AudioPaths.VOICE_TURN)
        check(turn.status == 200 && turn.stream != null) { "voice turn streams: ${turn.status} ${turn.body}" }
        val events = readEvents(turn.stream!!)
        check(events.map { it.first }.collapsed() == listOf("start", "transcribing", "transcript", "answering", "answer", "speak", "done")) { "voice turn events: ${events.map { it.first }} ${events.lastOrNull()}" }
        val answer = JsonParser.parseString(events.first { it.first == "answer" }.second).asJsonObject
        check(answer.get("text").asString == "42") { "the model answered: $answer" }
        check(f.turns.last().first.last().let { it.role == "user" && it.content == "hello world" }) { "the transcript is the user message: ${f.turns.last().first.last()}" }
        check(JsonParser.parseString(events.first { it.first == "speak" }.second).asJsonObject.get("language").asString == "en")
        check(post(path = AudioPaths.VOICE_TURN, streaming = false).let { it.status == 400 && code(it) == "STREAMING_REQUIRED" })
        check(post("request" to """{"messages":[]}""", path = AudioPaths.VOICE_TURN).let { it.status == 400 && code(it) == "INVALID_VOICE_REQUEST" })
        check(post("request" to "not json", path = AudioPaths.VOICE_TURN).status == 400)
        check(post(path = AudioPaths.VOICE_TURN, file = "RIFX".toByteArray() + ByteArray(20)).status == 415)
        check(gateway.dispatch("DELETE", "${AudioPaths.VOICE_TURN}/00000000-0000-0000-0000-000000000000", bearer, null).status == 404)

        // A voice turn can be cancelled by id while its STT job is queued: stage stt, and the model is never asked.
        run {
            val turnsBefore = f.turns.size
            val blocker = Blocker(f.jobs, f.other)
            val started = post(path = AudioPaths.VOICE_TURN).stream!!
            val head = ByteArray(200).let { buffer -> String(buffer, 0, started.read(buffer)) }
            val id = Regex("\"id\":\"([0-9a-f-]{36})\"").find(head)!!.groupValues[1]
            val foreign = "Bearer ${f.otherKey.secret}"
            check(gateway.dispatch("DELETE", "${AudioPaths.VOICE_TURN}/$id", foreign, null).status == 404) { "another user cannot cancel the turn" }
            check(gateway.dispatch("DELETE", "${AudioPaths.VOICE_TURN}/$id", bearer, null).status == 200)
            val rest = String(started.readAllBytes()); started.close()
            check("event: cancelled" in rest && "\"stage\":\"stt\"" in rest && "event: transcript" !in rest) { "cancelled at stt: $rest" }
            blocker.release()
            check(f.turns.size == turnsBefore) { "the model was never asked" }
        }

        // The client disconnects while its transcription runs: the route stops waiting, answers CLIENT_DISCONNECTED and the engine is
        // told to stop, even though this key has no jobs:cancel scope. The audio slot of the key is free again afterwards.
        run {
            val holding = FakeSpeech { _, fake -> fake.hold() }
            val heldService = SpeechService(f.jobs, SpeechEngineHolder({ null }, { "/models/ggml-fake.bin" }, { true }, { holding }))
            val limited = Gateway(f.keys, f.jobs, tools = f.broker, conversations = f.conversations, speech = heldService, limiter = RequestRateLimiter.unlimited())
            val noCancel = f.keys.issue(f.master, Channel.NATIVE, "no-cancel", setOf("inference:submit"))
            val connected = java.util.concurrent.atomic.AtomicBoolean(true)
            val answer = java.util.concurrent.atomic.AtomicReference<Reply>()
            val caller = Thread { answer.set(limited.dispatch("POST", AudioPaths.TRANSCRIPTIONS, "Bearer ${noCancel.secret}", type,
                multipart(boundary, Triple("file", "speech.wav", audio)), true, connected = { connected.get() })) }.apply { start() }
            check(holding.running.await(10, TimeUnit.SECONDS)) { "the transcription started" }
            connected.set(false); caller.join(10_000)
            check(!caller.isAlive && answer.get().status == 503 && code(answer.get()) == "CLIENT_DISCONNECTED") { "disconnect ends the wait: ${answer.get()}" }
            waitFor("the engine received the stop") { holding.cancelRequested }
            waitFor("the job ended") { f.jobs.scheduler.runningCount() == 0 }
        }

        // No model: a clear 503 for both routes, and nothing is queued.
        modelPath = null
        check(post().let { it.status == 503 && code(it) == "SPEECH_UNAVAILABLE" && "No speech-to-text model is installed" in it.body })
        check(JsonParser.parseString(post().body).asJsonObject.get("speechCode").asString == "NO_MODEL") { "the 503 names why, keeping SPEECH_UNAVAILABLE as code" }
        check(post(path = AudioPaths.VOICE_TURN).status == 503)
        check(gateway.dispatch("GET", "/api/capabilities", bearer, null).body.let { JsonParser.parseString(it).asJsonObject.getAsJsonObject("speechToText").get("available").asBoolean.not() })
        check(Gateway(f.keys, f.jobs, speech = null, limiter = RequestRateLimiter.unlimited()).dispatch("POST", AudioPaths.TRANSCRIPTIONS, bearer, type, multipart(boundary, Triple("file", "a.wav", audio))).status == 503)
    }

    // The real engine through the same route, when the library and a model are present (CI without downloads skips).
    val library = File(System.getenv("NODELLM_STT_LIBRARY") ?: "build/stt-host/libnodellm-stt.so")
    val realModel = File(System.getenv("NODELLM_STT_MODEL") ?: "build/stt-models/ggml-tiny.bin")
    val sample = File("test-fixtures/speech/jfk.wav")
    if (!library.isFile || !realModel.isFile || !sample.isFile) println("SKIP real-engine transcription route: library, model or sample missing (docs/speech.md)")
    else {
        WhisperRuntime.install { System.load(library.absolutePath) }
        val keys = KeyRegistry(); val master = Identity("master", "native", Role.MASTER, Scopes.user)
        val key = keys.issue(master, Channel.NATIVE, "client", Scopes.user)
        JobEngine(PriorityScheduler(QueuePolicy()), null).use { jobs ->
            SpeechEngineHolder({ WhisperRuntime.loadError }, { realModel.path }, { File(it).isFile }).use { holder ->
                val gateway = Gateway(keys, jobs, speech = SpeechService(jobs, holder), limiter = RequestRateLimiter.unlimited())
                val reply = gateway.dispatch("POST", AudioPaths.TRANSCRIPTIONS, "Bearer ${key.secret}", "multipart/form-data; boundary=b", multipart("b", Triple("file", "jfk.wav", sample.readBytes())))
                val words = JsonParser.parseString(reply.body).asJsonObject.get("text").asString.lowercase()
                check(reply.status == 200 && "country" in words) { "real transcription through the route: ${reply.status} ${reply.body.take(200)}" }
            }
        }
    }
    folder.deleteRecursively()
    println("Transcription route checks passed: WAV decoding and limits, multipart, auth/scope/format errors, response formats, queue limit, voice turn end to end, cancel by id, unavailable states")
}
