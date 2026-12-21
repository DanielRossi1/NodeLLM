package nodellm.gateway

import com.google.gson.JsonObject
import nodellm.core.*

/**
 * microphone_transcribe end to end on the host: one capture, then one job on the node's speech queue for the master. Fake
 * microphone and fake engine; the queue, the speech service and the tool layer are the real ones.
 */
fun main() {
    val master = Identity("master", "native-master", Role.MASTER, Scopes.user)
    val english = ActiveSpeechModelRef("ggml-base.en", "/models/ggml-base.en.bin", "Base English", multilingual = false)
    val multilingual = english.copy(id = "ggml-base", path = "/models/ggml-base.bin", displayName = "Base", multilingual = true)

    // One fixture: a fake microphone and engine, the real queue and speech service, and the tool connection built from them.
    class Rig(val engine: FakeSpeech = FakeSpeech(), var model: ActiveSpeechModelRef? = multilingual, var preferred: String? = null,
              val microphone: FakeMicrophone = FakeMicrophone()) : AutoCloseable {
        val jobs = JobEngine(PriorityScheduler(QueuePolicy()), null)
        private val service = SpeechService(jobs, fakeHolder(engine))
        private val activeModel = object : ActiveSpeechModel { override fun current(): ActiveSpeechModelRef? = model }
        private val transcription = QueuedMicrophoneTranscription(microphone, { service }, { activeModel }, master, { preferred })
        val connection = BuiltinConnection(BuiltinTools.standard({ 0L },
            sources = ServiceSources.NONE.copy(microphone = microphone, transcription = transcription)), setOf(BuiltinService.MICROPHONE))
        fun call(arguments: JsonObject = JsonObject()): Pair<String, Boolean> = connection.call("microphone_transcribe", arguments)
        override fun close() = jobs.close()
    }

    fun args(vararg pairs: Pair<String, Any>) = argumentsWith(*pairs)

    // The tool is described for the model and names no platform recognizer.
    val definition = BuiltinToolSet.all({ 0L }, DeviceStatusSource.NONE, ServiceSources.NONE).single { it.name == "microphone_transcribe" }
    check(!definition.description.contains("recognizer", ignoreCase = true)) { "the tool no longer names an Android recognizer" }

    // Queued path: one capture, one job for the master, the engine's text returned with its language.
    Rig().use { rig ->
        val result = rig.call()
        check(result == ("Transcript of up to 10 seconds (on-device, language: en, 0.1 s recorded):\nhello world" to false)) { "transcript text: $result" }
        check(rig.microphone.recordCalls == listOf(10)) { "one capture of the default 10 seconds" }
        check(rig.microphone.inputs == listOf(MicrophoneInput.CONVERSATION)) { "transcription reads the conversation input, not the raw signal" }
        check(rig.engine.calls.size == 1) { "exactly one queued speech job per call" }
        check(rig.engine.languages.last() == null) { "no language when neither the call nor the profile names one" }
    }

    // Language precedence: explicit argument (BCP-47 reduced to the engine code), then the owner's profile, multilingual only.
    Rig(preferred = "de").use { rig ->
        rig.call(args("language" to "it-IT"))
        check(rig.engine.languages.last() == "it") { "an explicit tag wins and becomes the engine code" }
        rig.call()
        check(rig.engine.languages.last() == "de") { "the profile preference applies when the call names none" }
    }
    Rig(preferred = "de").use { rig ->
        rig.model = english
        rig.call()
        check(rig.engine.languages.last() == null) { "an English-only model never receives a language" }
        rig.call(args("language" to "fr"))
        check(rig.engine.languages.last() == null) { "an explicit language is also ignored by an English-only model" }
    }

    // No active speech model: a clear failed result, and nothing is recorded or queued.
    Rig().use { rig ->
        rig.model = null
        check(rig.call() == ("No speech model is active. Install one in Models." to true)) { "no model says where to install one" }
        check(rig.microphone.recordCalls.isEmpty() && rig.engine.calls.isEmpty()) { "without a model nothing is recorded or queued" }
    }

    // Empty transcript: the engine heard nothing; the tool says so as a plain answer, not a failure.
    Rig(engine = FakeSpeech { _, _ -> Transcription("  ", "en", 100, 5) }).use { rig ->
        check(rig.call() == ("No speech was heard." to false)) { "an empty transcript is 'No speech was heard.'" }
    }

    // Muted and empty recordings never reach the engine.
    Rig().use { rig ->
        rig.microphone.audio = ShortArray(1600)
        check(rig.call() == (MicrophoneBridge.MUTED to true)) { "all-zero audio is the muted message" }
        rig.microphone.audio = ShortArray(0)
        check(rig.call() == (MicrophoneBridge.NO_AUDIO to true)) { "no samples are refused" }
        check(rig.engine.calls.isEmpty()) { "muted or empty audio is never queued" }
    }

    // Permission denied and a microphone that cannot open: refused before any job.
    Rig().use { rig ->
        rig.microphone.denied = true
        check(rig.call() == ("Android permission not granted." to true)) { "permission denied is reported" }
        rig.microphone.denied = false
        rig.microphone.unavailable = true
        check(rig.call() == ("The microphone could not be opened." to true)) { "a microphone that cannot open is reported" }
        check(rig.engine.calls.isEmpty()) { "no job is queued without a recording" }
    }

    // Regression: the Android SpeechRecognizer path failed with "speech recognition is not available"; the engine path does not.
    Rig().use { rig ->
        val (text, failed) = rig.call()
        check(!failed && !text.contains("recognizer", ignoreCase = true) && !text.contains("not available")) { "no recognizer refusal on the engine path" }
    }

    // A failed engine job is reported as a failed result with the engine's generic text.
    Rig(engine = FakeSpeech { _, _ -> throw IllegalStateException("native crash in /data/models") }).use { rig ->
        check(rig.call() == ("Transcription failed. Check the speech model and free RAM." to true)) { "engine failure is generic, no device paths" }
    }

    // Bounds: 1..30 seconds and a valid tag are checked before the microphone is opened.
    Rig().use { rig ->
        check(rig.call(args("max_seconds" to 31)).second) { "31 seconds is refused" }
        check(rig.call(args("language" to "english")).second) { "a malformed language is refused" }
        check(rig.microphone.recordCalls.isEmpty()) { "refused arguments never record" }
        check(!rig.call(args("max_seconds" to 30)).second && rig.microphone.recordCalls == listOf(30)) { "30 seconds is allowed" }
    }

    println("Microphone transcription checks passed: one capture and one queued speech job per call, language precedence (explicit, profile, English-only), no-model message, empty transcript, muted and empty audio, permission and capture refusals, engine failure text, bounds, recognizer regression")
}
