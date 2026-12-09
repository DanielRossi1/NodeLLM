package nodellm.android

import android.app.Instrumentation
import android.os.Bundle
import android.os.SystemClock
import nodellm.core.ChatMessage
import nodellm.core.GenerationParameters
import java.io.File

/**
 * Test task "vision" (arguments: model, projector = names under files/smoke/vision, context, threads): loads the language
 * model in a separate backend, probes the projector twice (load, report, free), then proves the text model still answers.
 * Negative probes: a missing file and a language-model GGUF used as projector must be refused without harming the model.
 * The resident engine is released first; the caller restarts the app afterwards. No capability flag or preference changes.
 */
object VisionTask {
    private fun fixture(context: android.content.Context, name: String): File {
        val directory = File(context.filesDir, "smoke/vision").canonicalFile
        return File(directory, name).canonicalFile.also { require(it.parentFile == directory && it.isFile) { "Fixture $name must be an app-private file under smoke/vision" } }
    }

    private fun view(report: ProjectorLoadReport) = mapOf("loaded" to report.loaded, "vision" to report.vision, "audio" to report.audio,
        "mrope" to report.mrope, "error" to report.error, "projectorType" to report.projectorType, "projectionDim" to report.projectionDim,
        "fileBytes" to report.fileBytes, "initMs" to report.initMs, "rssDeltaBytes" to report.rssDeltaBytes)

    private fun answer(backend: NativeBackend): String {
        val out = StringBuilder()
        backend.generate("vision", listOf(ChatMessage("user", "Say hello. /no_think")), GenerationParameters(16, 0.0, 1.0, nodeClock = FixedClock.NOW), { false }) { out.append(it) }
        return out.toString()
    }

    fun run(instrumentation: Instrumentation, arguments: Bundle): Map<String, Any?> {
        val context = instrumentation.targetContext
        val node = (context.applicationContext as NodeApplication).node
        val report = linkedMapOf<String, Any?>("release" to BenchTask.releaseResidentEngine(instrumentation, node))
        val model = fixture(context, arguments.getString("model") ?: error("Missing model"))
        val projector = fixture(context, arguments.getString("projector") ?: error("Missing projector"))
        val threads = (arguments.getString("threads") ?: "4").toInt().also { check(it in 1..8) }
        report["memoryBefore"] = BenchEnv.memory()
        val backend = NativeBackend()
        try {
            val start = SystemClock.elapsedRealtime()
            backend.load(model, "vision", (arguments.getString("context") ?: "512").toInt(), threads)
            report["textLoadMs"] = SystemClock.elapsedRealtime() - start
            report["memoryTextLoaded"] = BenchEnv.memory()
            val firstAnswer = answer(backend)
            val first = VisionProjectorProbe.probe(backend, projector)
            report["probe1"] = view(first); report["memoryProjectorFreed1"] = BenchEnv.memory()
            val second = VisionProjectorProbe.probe(backend, projector)
            report["probe2"] = view(second); report["memoryProjectorFreed2"] = BenchEnv.memory()
            val missing = VisionProjectorProbe.probe(backend, File(projector.parentFile, "absent.gguf"))
            val wrongFile = VisionProjectorProbe.probe(backend, model)
            report["missingFile"] = view(missing); report["languageModelAsProjector"] = view(wrongFile)
            val after = answer(backend)
            report["textBefore"] = firstAnswer; report["textAfter"] = after
            check(first.usable && second.usable) { "Projector did not load with vision support: ${first.error} ${second.error}" }
            check(!missing.usable && missing.error.isNotEmpty() && !wrongFile.usable && wrongFile.error.isNotEmpty()) { "Invalid projectors must be refused with a reason" }
            check(after.isNotBlank() && after == firstAnswer) { "The text model changed after the projector probes" }
        } finally { backend.close() }
        return report
    }
}
