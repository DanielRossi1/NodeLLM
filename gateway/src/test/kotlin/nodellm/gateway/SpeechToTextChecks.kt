package nodellm.gateway

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/** Pure PCM and adapter-contract checks always run; the native transcription checks skip when the library or model is absent. */
private fun wavSamples(file: File): FloatArray {
    val bytes = file.readBytes()
    check(String(bytes, 0, 4) == "RIFF" && String(bytes, 8, 4) == "WAVE") { "Not a WAV file" }
    var offset = 12
    while (offset + 8 <= bytes.size) {
        val id = String(bytes, offset, 4)
        val size = ByteBuffer.wrap(bytes, offset + 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
        if (id == "fmt ") {
            val fmt = ByteBuffer.wrap(bytes, offset + 8, 16).order(ByteOrder.LITTLE_ENDIAN)
            check(fmt.short.toInt() == 1 && fmt.short.toInt() == 1 && fmt.int == Pcm.SPEECH_RATE) { "Fixture must be 16 kHz mono PCM" }
            fmt.int; fmt.short; check(fmt.short.toInt() == 16) { "Fixture must be 16-bit" }
        }
        if (id == "data") {
            val shorts = ShortArray(size / 2)
            ByteBuffer.wrap(bytes, offset + 8, size).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(shorts)
            return Pcm.toFloat(shorts)
        }
        offset += 8 + size + (size and 1)
    }
    error("No data chunk")
}

fun main() {
    // Pcm helpers.
    check(Pcm.toFloat(shortArrayOf(0, 16384, -32768)).contentEquals(floatArrayOf(0f, 0.5f, -1f)))
    val tone = FloatArray(48_000) { (it % 100) / 100f }
    val same = Pcm.resample(tone, 48_000, 48_000)
    check(same === tone)
    check(Pcm.resample(tone, 48_000).size == 16_000)
    check(Pcm.resample(FloatArray(8_000) { 0.25f }, 8_000).let { it.size == 16_000 && it.all { v -> abs(v - 0.25f) < 1e-6f } })
    check(runCatching { Pcm.resample(tone, 0) }.isFailure)
    // Downsampling is low-passed: a 12 kHz tone at 48 kHz (which plain decimation folds to 4 kHz at full level) is removed, a 3 kHz tone passes.
    fun level(frequency: Double): Double {
        val signal = FloatArray(48_000) { (0.5 * kotlin.math.sin(2 * Math.PI * frequency * it / 48_000)).toFloat() }
        val out = Pcm.resample(signal, 48_000)
        check(out.size == 16_000) { "length kept: ${out.size}" }
        return kotlin.math.sqrt(out.drop(400).take(15_000).sumOf { (it * it).toDouble() } / 15_000) / (0.5 / kotlin.math.sqrt(2.0))
    }
    check(level(12_000.0) < 0.02 && level(3_000.0) > 0.95) { "anti-alias: ${level(12_000.0)} / ${level(3_000.0)}" }
    check(SpeechThreads.cap(1) == 1 && SpeechThreads.cap(4) == 2 && SpeechThreads.cap(8) == 4 && SpeechThreads.cap(64) == 4)

    windowFormulaChecks()

    val library = File(System.getenv("NODELLM_STT_LIBRARY") ?: "build/stt-host/libnodellm-stt.so")
    val model = File(System.getenv("NODELLM_STT_MODEL") ?: "build/stt-models/ggml-tiny.bin")
    val sample = File("test-fixtures/speech/jfk.wav")
    if (!library.isFile || !model.isFile) {
        println("SKIP native speech checks: ${if (!library.isFile) "library ${library.path} missing (tools/build-stt.sh host)" else "model ${model.path} missing (docs/speech.md)"}")
        println("SpeechToText checks passed (pure part only)")
        return
    }
    WhisperRuntime.install { System.load(library.absolutePath) }
    check(WhisperRuntime.available) { "Library failed to load: ${WhisperRuntime.loadError}" }
    val audio = wavSamples(sample)
    val vad = File(System.getenv("NODELLM_STT_VAD") ?: "build/stt-models/ggml-silero-v6.2.0.bin").takeIf { it.isFile }
    if (vad == null) println("SKIP VAD checks: VAD model missing (tools/fetch-stt-vad.py)")
    WhisperSpeechToText(maximumThreads = 4, decoding = SpeechDecoding(vadModelPath = vad?.absolutePath)).use { stt ->
        check(stt.loaded == null)
        check(runCatching { stt.transcribe(audio, 16_000) }.exceptionOrNull() is IllegalStateException) { "transcribe without a model must fail clearly" }
        check(runCatching { stt.transcribe(FloatArray(0), 16_000) }.exceptionOrNull() is IllegalArgumentException)
        check(runCatching { stt.transcribe(audio, 16_000, "not a code!") }.exceptionOrNull() is IllegalArgumentException)
        stt.load(model.path)
        check(stt.loaded?.id == "tiny" && stt.loaded?.multilingual == true)
        val first = stt.transcribe(audio, 16_000, null)
        println("transcript: ${first.text}")
        val lower = first.text.lowercase()
        check(listOf("ask not", "country").all { it in lower }) { "Unexpected transcript: ${first.text}" }
        check(first.language == "en") { "Language was ${first.language}" }
        check(abs(first.durationMs - 11_000) < 50 && first.processingMs > 0)
        println("tiny: audio=${first.durationMs}ms processing=${first.processingMs}ms rtf=${"%.3f".format(first.processingMs.toDouble() / first.durationMs)}")
        // A forced language gives the same content.
        check(stt.transcribe(audio, 16_000, "en").text.lowercase().contains("ask not"))
        // Determinism of the stage output: greedy decoding returns the same final text for the same PCM.
        check(stt.transcribe(audio, 16_000, null).text == first.text) { "Transcript must be deterministic" }
        // Cancellation: a long input stops promptly with SpeechCancelled and the engine stays usable afterwards.
        val long = FloatArray(audio.size * 12) { audio[it % audio.size] }
        var outcome: Throwable? = null
        val started = System.nanoTime()
        val worker = Thread { outcome = runCatching { stt.transcribe(long, 16_000) }.exceptionOrNull() }
        worker.start()
        // A cancel is only defined for a job that has been submitted to the engine; under load the worker thread may not have
        // reached the native call yet, so cancel repeatedly (idempotent) until the job ends instead of guessing a delay.
        val deadline = System.nanoTime() + 60_000_000_000L
        while (worker.isAlive && System.nanoTime() < deadline) { stt.cancel(); worker.join(50) }
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        check(!worker.isAlive && outcome is SpeechCancelled) { "Cancel must end the job with SpeechCancelled, got $outcome" }
        println("cancel: stopped after ${elapsedMs}ms")
        check(stt.transcribe(audio, 16_000).text == first.text) { "Engine must work after a cancel" }
        if (vad != null) vadSmoke(stt, audio)
    }
    windowSmoke(model, vad, audio)
    println("SpeechToText checks passed")
}

/** The encoder-window rule (same cases as native/stt/audio_ctx_test.cpp) and the validation of [SpeechEncoderWindow]. */
private fun windowFormulaChecks() {
    val rule = SpeechEncoderWindow.Companion::dynamicPositions
    check(rule(48_000, 64, 128) == 214 && rule(48_000, 0, 0) == 150 && rule(48_001, 0, 0) == 151)
    check(rule(3_200, 32, 256) == 256 && rule(16_000L * 30, 0, 0) == 1500 && rule(16_000L * 120, 64, 128) == 1500)
    check(rule(16_000, 0, 4_000) == 1500 && rule(16_000, -50, -9) == 50)
    var last = 0
    for (samples in 0L..16_000L * 31 step 777) { val c = rule(samples, 64, 128); check(c >= last); last = c }
    val window = SpeechEncoderWindow(dynamic = true, marginPositions = 64, minPositions = 128, shortClipMaxSeconds = 12f)
    check(window.positionsFor(16_000L * 3) == 214) { "3 s clip: ${window.positionsFor(16_000L * 3)}" }
    check(window.positionsFor(16_000L * 13) == 1500) { "longer than the short-clip limit keeps the full window" }
    check(SpeechEncoderWindow.FULL.positionsFor(16_000L * 3) == 1500)
    check(SpeechEncoderWindow(fixedPositions = 512).positionsFor(16_000L * 20) == 512)
    check(runCatching { SpeechEncoderWindow(marginPositions = -1) }.isFailure && runCatching { SpeechEncoderWindow(minPositions = 1501) }.isFailure)
    check(runCatching { SpeechEncoderWindow(fixedPositions = 1501) }.isFailure && runCatching { SpeechEncoderWindow(shortClipMaxSeconds = -1f) }.isFailure)
    check(SpeechDecoding().window == SpeechEncoderWindow() && SpeechEncoderWindow().dynamic)
}

/**
 * The window parameters reach the engine: a short clip uses the dynamic window and still carries the right words, a clip above the
 * short-clip limit and the full-window setting use 1500, and a fixed window is honoured. Same fixture and engine as above.
 */
private fun windowSmoke(model: File, vad: File?, jfk: FloatArray) {
    fun run(window: SpeechEncoderWindow, pcm: FloatArray): RawTranscription {
        val runtime = WhisperRuntime()
        try {
            runtime.load(model.path, 4, SpeechDecoding(vadModelPath = vad?.absolutePath, window = window))
            return runtime.transcribe(pcm, "en", false, 4)!!
        } finally { runtime.close() }
    }
    fun text(raw: RawTranscription) = raw.segments.joinToString("") { it.text }.lowercase()
    val padded = FloatArray(4_000) + jfk + FloatArray(4_000)
    val expected = SpeechEncoderWindow().positionsFor(padded.size.toLong())
    check(expected in 600..750) { "11.5 s clip should need 600 to 750 positions, got $expected" }
    val fast = run(SpeechEncoderWindow(), padded)
    check(fast.audioContext == expected && fast.audioContext < 1500) { "dynamic window ${fast.audioContext}, expected $expected" }
    check(listOf("ask not", "country").all { it in text(fast) }) { "Dynamic window lost words: '${text(fast)}'" }
    val full = run(SpeechEncoderWindow.FULL, padded)
    check(full.audioContext == 1500 && "ask not" in text(full))
    val longClip = run(SpeechEncoderWindow(shortClipMaxSeconds = 5f), padded)
    check(longClip.audioContext == 1500 && "ask not" in text(longClip)) { "above the short-clip limit the full window is used" }
    check(run(SpeechEncoderWindow(fixedPositions = 1000), padded).audioContext == 1000)
    println("window smoke: dynamic ${fast.audioContext} positions in ${fast.processingMs} ms, full 1500 in ${full.processingMs} ms")
}

/** Host smoke with VAD on: silence gives no text, noise gives no stock hallucination; the no-VAD engine is printed for comparison. */
private fun vadSmoke(stt: WhisperSpeechToText, speech: FloatArray) {
    val silence = FloatArray(16_000 * 5)
    val quiet = stt.transcribe(silence, 16_000)
    println("vad silence: text='${quiet.text}' processing=${quiet.processingMs}ms")
    check(quiet.text.isEmpty()) { "Silence with VAD must give no text, got '${quiet.text}'" }
    val random = java.util.Random(7)
    val hiss = FloatArray(16_000 * 5) { (random.nextFloat() * 2f - 1f) * 0.05f }
    val noise = stt.transcribe(hiss, 16_000)
    println("vad noise: text='${noise.text}' processing=${noise.processingMs}ms")
    check(SpeechTextFilter.HALLUCINATIONS.none { SpeechTextFilter.normalize(noise.text).contains(it) }) { "Noise produced a stock hallucination: '${noise.text}'" }
    // Speech with leading and trailing silence keeps the words (the padding must not clip the onsets).
    val padded = FloatArray(16_000) + speech + FloatArray(16_000)
    val framed = stt.transcribe(padded, 16_000).text.lowercase()
    println("vad padded jfk: '$framed'")
    check(listOf("ask not", "country").all { it in framed }) { "Padded speech lost words: '$framed'" }
    WhisperSpeechToText(maximumThreads = 4).use { plain ->
        plain.load(File(System.getenv("NODELLM_STT_MODEL") ?: "build/stt-models/ggml-tiny.bin").path)
        println("no-VAD silence: text='${plain.transcribe(silence, 16_000).text}'")
    }
}
