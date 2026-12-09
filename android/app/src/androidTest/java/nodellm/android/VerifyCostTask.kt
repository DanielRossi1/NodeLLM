package nodellm.android

import android.app.Instrumentation
import android.os.Bundle
import java.io.File

/**
 * Test task "verify" (arguments: model under files/models or files/smoke, context, threadsBatch, rows such as "1,4,5,8", reps).
 * Times one verification batch per row count with the engine's batch pool (threads_batch); the first repetition is a warm-up.
 * The resident engine is released first; no product setting is changed.
 */
object VerifyCostTask {
    private const val MAX_BATTERY_C = 35.0

    fun run(instrumentation: Instrumentation, arguments: Bundle): Map<String, Any?> {
        val context = instrumentation.targetContext
        val node = (context.applicationContext as NodeApplication).node
        val report = linkedMapOf<String, Any?>("release" to BenchTask.releaseResidentEngine(instrumentation, node))
        val file = File(context.filesDir, arguments.getString("model") ?: error("Missing model")).canonicalFile
        require(file.isFile && file.name.endsWith(".gguf") && file.parentFile?.name in setOf("models", "smoke")) { "Model must be an app-private GGUF" }
        check(file.length() * 10 <= node.modelStorage.availableRam() * 6) { "Model exceeds 60% of free RAM" }
        val contextSize = (arguments.getString("context") ?: "2048").toInt().also { check(it in 1024..4096) }
        val threadsBatch = (arguments.getString("threadsBatch") ?: "4").toInt().also { check(it in 1..8) }
        val reps = (arguments.getString("reps") ?: "5").toInt().also { check(it in 2..32) }
        val rows = (arguments.getString("rows") ?: "1,4,5,8").split(",").map { it.trim().toInt() }
        report["model"] = file.name
        report["threadsBatch"] = threadsBatch
        val backend = NativeBackend()
        try {
            backend.load(file, "verify", contextSize, 4, threadsBatch = threadsBatch)
            report["loadSummary"] = backend.loadSummary
            for (count in rows) {
                check((BenchEnv.batteryC(context) ?: 0.0) < MAX_BATTERY_C) { "Battery over $MAX_BATTERY_C C" }
                val times = NativeTuningJni.nativeVerifyBench(backend.handle, count, reps) ?: error("Measurement yielded")
                report["rows=$count"] = mapOf("ms" to times.toList(), "medianMs" to times.drop(1).sorted()[(times.size - 1) / 2],
                    "batteryC" to BenchEnv.batteryC(context))
            }
        } finally { backend.close() }
        return report
    }
}
