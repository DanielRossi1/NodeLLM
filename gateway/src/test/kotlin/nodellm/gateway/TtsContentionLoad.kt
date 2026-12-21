package nodellm.gateway

import nodellm.core.TtsCatalog
import java.io.File

/**
 * Not a check (it is not in tools/kotlin-checks.txt): a steady synthesis load for measuring what a concurrent voice costs a generation on this host
 * (docs/speech.md, "Speaking while the model writes"). `java -cp <classpath> nodellm.gateway.TtsContentionLoadKt <threads> <seconds>` synthesises
 * Italian sentences back to back for the given time with the real engine and prints the audio produced and the real-time factor.
 */
fun main(args: Array<String>) {
    val threads = args.getOrNull(0)?.toIntOrNull() ?: SpeechThreads.CONCURRENT_SYNTHESIS
    val seconds = args.getOrNull(1)?.toLongOrNull() ?: 30L
    val library = File(System.getenv("NODELLM_TTS_LIBRARY") ?: "build/speech-onnx/host/libnodellm-speech.so")
    val folder = File(System.getenv("NODELLM_TTS_MODEL_DIR") ?: "build/speech-models/supertonic3")
    val manifest = TtsCatalog.SUPERTONIC_3_INT8
    if (!library.isFile || !manifest.files.all { File(folder, it.name).let { f -> f.isFile && f.length() == it.bytes } }) { println("SKIPPED: library or voice package missing"); return }
    SherpaRuntime.install { System.load(library.absolutePath) }
    val engine = sherpaSpeechFactory(threads = { threads })(ActiveTtsModelRef("host-voice", manifest, folder.absolutePath, 0, 1.0f))
    val text = "Questa è una frase di prova abbastanza lunga da occupare il motore di sintesi per un paio di secondi di calcolo."
    println("READY threads=$threads")
    val end = System.nanoTime() + seconds * 1_000_000_000L
    var audioMs = 0L; var genMs = 0L; var calls = 0
    while (System.nanoTime() < end) {
        val result = engine.synthesize(text, 0, 1.0f, "it") { _, _ -> true }
        audioMs += result.audioMillis; genMs += result.processingMillis; calls++
    }
    println("LOAD threads=$threads calls=$calls audioMs=$audioMs genMs=$genMs rtf=${"%.3f".format(java.util.Locale.ROOT, genMs.toDouble() / audioMs)}")
    engine.close()
}
