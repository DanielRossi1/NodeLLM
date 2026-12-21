package nodellm.gateway

import nodellm.core.TtsCatalog
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * The real engine on the host: three Italian sentences through [SherpaTextToSpeech] and the library from tools/build-speech-onnx.sh host.
 * SKIPS (and says so) when the library or the voice package folder is missing: override with NODELLM_TTS_LIBRARY and NODELLM_TTS_MODEL_DIR.
 * Asserts sample rate, non-silence, no clipping, a plausible duration per character and the cancel path; prints measured speed.
 * Writes the audio to build/speech-samples/ for listening (the voice quality is judged by a person, not by this check).
 */
fun main() {
    val library = File(System.getenv("NODELLM_TTS_LIBRARY") ?: "build/speech-onnx/host/libnodellm-speech.so")
    val folder = File(System.getenv("NODELLM_TTS_MODEL_DIR") ?: "build/speech-models/supertonic3")
    val manifest = TtsCatalog.SUPERTONIC_3_INT8
    if (!library.isFile || !manifest.files.all { File(folder, it.name).let { f -> f.isFile && f.length() == it.bytes } }) {
        println("SupertonicSmokeChecks SKIPPED: library ${library.path} or voice package ${folder.path} is missing")
        return
    }
    SherpaRuntime.install { System.load(library.absolutePath) }
    check(SherpaRuntime.available) { "library did not load: ${SherpaRuntime.loadError}" }
    check(SherpaRuntime().runtimeInfo().isNotBlank())
    val ref = ActiveTtsModelRef("host-voice", manifest, folder.absolutePath, 0, 1.0f)
    val loadStart = System.nanoTime()
    val engine = sherpaSpeechFactory { 4 }(ref)
    val loadMillis = (System.nanoTime() - loadStart) / 1_000_000
    val outDir = File("build/speech-samples").apply { mkdirs() }
    try {
        check(engine.loaded!!.sampleRate == 44_100 && engine.loaded!!.voices == 10) { "${engine.loaded}" }
        val sentences = listOf(
            "Buongiorno, oggi è il venti dicembre e sono le quindici e trenta.",
            "Ho prenotato tre biglietti per il meeting di domani, il costo totale è di mille duecentocinquanta euro.",
            "Ricordati di fare il backup prima di scaricare l'aggiornamento del sistema.")
        println("TTS host smoke: load ${loadMillis} ms, threads ${engine.threads}, steps ${SherpaTextToSpeech.DEFAULT_STEPS}")
        val factors = mutableListOf<Double>()
        sentences.forEachIndexed { index, text ->
            val pcm = ByteArrayOutputStream(); var peak = 0f; var energy = 0.0; var count = 0L; var chunks = 0
            val result = engine.synthesize(text, 0, 1.0f, "it") { samples, rate ->
                check(rate == 44_100); chunks++
                samples.forEach { peak = maxOf(peak, kotlin.math.abs(it)); energy += it * it }; count += samples.size
                WavEncoder.pcm16(samples, pcm); true
            }
            val rms = kotlin.math.sqrt(energy / count)
            val seconds = count / 44_100.0
            check(result.sampleRate == 44_100 && result.sampleCount == count && chunks >= 1) { "$result" }
            check(rms > 0.01 && peak <= 1.0f) { "audible and not clipped: rms=$rms peak=$peak" }
            check(seconds in 0.03 * text.length..0.15 * text.length) { "duration $seconds s for ${text.length} characters" }
            File(outDir, "supertonic3-it-service-${index + 1}.wav").writeBytes(WavEncoder.wav(44_100, pcm.toByteArray()))
            factors += result.realTimeFactor
            println("  sentence ${index + 1}: ${text.length} chars, audio ${"%.2f".format(java.util.Locale.ROOT, seconds)} s, gen ${result.processingMillis} ms, " +
                "first audio ${result.firstAudioMillis} ms, chunks $chunks, RTF ${"%.3f".format(java.util.Locale.ROOT, result.realTimeFactor)}")
        }
        println("  median RTF ${"%.3f".format(java.util.Locale.ROOT, factors.sorted()[factors.size / 2])}")

        // Cancel: a sink that stops after the first chunk ends a long text early.
        val long = (1..12).joinToString(" ") { "Questa è la frase numero $it del lungo paragrafo di prova." }
        var chunks = 0
        val stopped = runCatching { engine.synthesize(long, 0, 1.0f, "it") { _, _ -> chunks++; false } }
        check(stopped.exceptionOrNull() is TtsCancelled && chunks == 1) { "the sink stopped the engine after one chunk: $chunks, ${stopped.exceptionOrNull()}" }
        check(engine.synthesize("Dopo l'interruzione funziona ancora.", 0, 1.0f, "it") { _, _ -> true }.sampleCount > 0) { "the engine works after a stop" }
        check(runCatching { engine.synthesize("x", 99, 1.0f, "it") { _, _ -> true } }.exceptionOrNull() is IllegalArgumentException) { "an unknown voice is refused" }
    } finally { engine.close() }
    println("SupertonicSmokeChecks passed")
}
