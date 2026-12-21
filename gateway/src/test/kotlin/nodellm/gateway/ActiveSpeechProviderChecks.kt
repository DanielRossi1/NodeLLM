package nodellm.gateway

import java.util.concurrent.atomic.AtomicInteger

/**
 * The Gateway reads its active speech model when a transcription request needs it, never at construction: the Android
 * NodeRuntime builds the Gateway before its own model storage exists, so an eager read would fail at startup.
 */
fun main() {
    ConversationFixture().use { f ->
        val stt = FakeSpeech()
        val reads = AtomicInteger()
        var multilingual = true
        val provider = object : ActiveSpeechModel {
            override fun current(): ActiveSpeechModelRef? {
                reads.incrementAndGet()
                return ActiveSpeechModelRef("fake", "/models/ggml-fake.bin", "Fake", multilingual)
            }
        }
        val gateway = Gateway(f.keys, f.jobs, speech = SpeechService(f.jobs, fakeHolder(stt)), limiter = RequestRateLimiter.unlimited(),
            activeSpeech = provider)
        check(reads.get() == 0) { "constructing the Gateway does not read the active speech model (reads=${reads.get()})" }

        val type = "multipart/form-data; boundary=active"
        fun post(language: String) = gateway.dispatch("POST", AudioPaths.TRANSCRIPTIONS, "Bearer ${f.key.secret}", type,
            multipart("active", Triple("file", "a.wav", wavBytes(listOf(0.1f, 0.2f, 0.3f))), Triple("language", null, language.toByteArray())), true)

        var before = reads.get()
        check(post("it").status == 200 && stt.languages.last() == "it") { "a multilingual model receives the language: ${stt.languages}" }
        check(reads.get() > before) { "the request reads the active speech model" }

        // The master switches the active model to an English-only one: the next request sees it without rebuilding the Gateway.
        multilingual = false
        before = reads.get()
        check(post("it").status == 200 && stt.languages.last() == null) { "the next request reads the changed model: ${stt.languages}" }
        check(reads.get() > before) { "the changed model is read at request time" }

        multilingual = true
        check(post("it").status == 200 && stt.languages.last() == "it") { "switching back to a multilingual model applies to the next request" }
    }
}
