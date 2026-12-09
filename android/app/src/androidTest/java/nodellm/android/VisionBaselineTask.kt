package nodellm.android

import android.app.Instrumentation
import android.os.Bundle
import java.io.File

/** Test task "visiontext" (model = file name under files/smoke/vision, context, threads): text-only hash without any projector. */
object VisionBaselineTask {
    fun run(instrumentation: Instrumentation, arguments: Bundle): Map<String, Any?> {
        val context = instrumentation.targetContext
        val node = (context.applicationContext as NodeApplication).node
        val report = linkedMapOf<String, Any?>("release" to BenchTask.releaseResidentEngine(instrumentation, node))
        val directory = File(context.filesDir, "smoke/vision").canonicalFile
        val model = File(directory, arguments.getString("model") ?: error("Missing model")).canonicalFile
        require(model.parentFile == directory && model.isFile) { "Model must be an app-private file under smoke/vision" }
        val backend = NativeBackend()
        try {
            backend.load(model, "vision", (arguments.getString("context") ?: "2048").toInt(), (arguments.getString("threads") ?: "4").toInt())
            report["textOnly"] = VisionTextHash.run(backend, "no projector")
        } finally { backend.close() }
        return report
    }
}
