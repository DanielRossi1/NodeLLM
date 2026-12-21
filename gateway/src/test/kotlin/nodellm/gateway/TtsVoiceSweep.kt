package nodellm.gateway

import java.io.File
import java.util.Locale

/**
 * Host tool, not a check: synthesizes every sentence of a fixture TSV (id, lang, text) with every voice of the app's Supertonic package, with the engine settings the
 * app uses by default (speed 1.0, standard quality), and writes 16 kHz mono WAVs plus manifest.tsv with the audio statistics (peak, rms, clipped samples, leading and
 * trailing silence, duration per character, real-time factor). tools/eval/tts-voice-pick.py then transcribes the clips and ranks the voices (docs/speech.md, "Choosing the default voice").
 * Usage: TtsVoiceSweepKt [fixture.tsv [outputDirectory]], defaults tools/eval/tts-voice-sentences.tsv and build/tts-voice-pick. Environment as SupertonicSmokeChecks
 * (NODELLM_TTS_LIBRARY, NODELLM_TTS_MODEL_DIR). Silent: nothing is played. SKIPS when the library or the voice package is missing.
 */
private const val PAD_SECONDS = 0.3
private const val FRAME_MILLIS = 10
private const val SILENCE_RMS = 0.005

fun main(args: Array<String>) {
    val library = File(System.getenv("NODELLM_TTS_LIBRARY") ?: "build/speech-onnx/host/libnodellm-speech.so")
    val folder = File(System.getenv("NODELLM_TTS_MODEL_DIR") ?: "build/speech-models/supertonic3")
    val manifest = nodellm.core.TtsCatalog.SUPERTONIC_3_INT8
    if (!library.isFile || !manifest.files.all { File(folder, it.name).let { f -> f.isFile && f.length() == it.bytes } }) {
        println("TtsVoiceSweep SKIPPED: library ${library.path} or voice package ${folder.path} is missing"); return
    }
    val fixture = File(args.getOrNull(0) ?: "tools/eval/tts-voice-sentences.tsv")
    val out = File(args.getOrNull(1) ?: "build/tts-voice-pick").apply { mkdirs() }
    val sentences = fixture.readLines().drop(1).filter { it.isNotBlank() }.map { it.split('\t').also { p -> require(p.size == 3) { "Bad fixture line: $it" } } }
    SherpaRuntime.install { System.load(library.absolutePath) }
    val engine = sherpaSpeechFactory { 4 }(ActiveTtsModelRef("host-voice", manifest, folder.absolutePath, 0, 1.0f))
    val rows = StringBuilder("voice\tvoice_name\tid\tlang\tfile\tchars\tseconds\trtf\tpeak\trms\tclipped\tlead_silence_s\ttrail_silence_s\tsec_per_char\ttext\n")
    try {
        engine.synthesize(sentences.first()[2], 0, 1.0f, sentences.first()[1]) { _, _ -> true } // warm-up, not recorded
        for (voice in manifest.voices) for ((id, lang, text) in sentences) {
            val chunks = ArrayList<FloatArray>(); var rate = 44_100
            val result = engine.synthesize(text, voice.id, 1.0f, lang) { samples, sampleRate -> rate = sampleRate; chunks += samples.copyOf(); true }
            val speech = chunks.fold(FloatArray(0)) { acc, c -> acc + c }
            val peak = speech.maxOfOrNull { Math.abs(it) } ?: 0f
            val rms = Math.sqrt(speech.fold(0.0) { a, s -> a + s * s } / speech.size.coerceAtLeast(1))
            val clipped = speech.count { Math.abs(it) >= 0.999f }
            val frame = rate * FRAME_MILLIS / 1000
            val loud = (0 until speech.size / frame).map { f -> Math.sqrt((0 until frame).fold(0.0) { a, i -> val s = speech[f * frame + i]; a + s * s } / frame) >= SILENCE_RMS }
            val lead = loud.indexOfFirst { it }.let { if (it < 0) loud.size else it } * FRAME_MILLIS / 1000.0
            val trail = loud.indexOfLast { it }.let { if (it < 0) loud.size else loud.size - 1 - it } * FRAME_MILLIS / 1000.0
            val resampled = Pcm.resample(speech, rate, 16_000)
            val pad = (PAD_SECONDS * 16_000).toInt()
            val clip = FloatArray(pad + resampled.size + pad).also { resampled.copyInto(it, pad) }
            val file = "${voice.name}-$id.wav"
            File(out, file).writeBytes(WavEncoder.wav(16_000, java.io.ByteArrayOutputStream().also { WavEncoder.pcm16(clip, it) }.toByteArray()))
            val seconds = speech.size.toDouble() / rate
            fun f(v: Double, d: Int = 3) = String.format(Locale.ROOT, "%.${d}f", v)
            rows.append(listOf(voice.id, voice.name, id, lang, file, text.length, f(seconds, 2), f(result.realTimeFactor), f(peak.toDouble()), f(rms, 4), clipped,
                f(lead, 2), f(trail, 2), f(seconds / text.length), text).joinToString("\t")).append('\n')
        }
    } finally { engine.close() }
    File(out, "manifest.tsv").writeText(rows.toString())
    println("TtsVoiceSweep wrote ${manifest.voices.size * sentences.size} clips to ${out.path}")
}
