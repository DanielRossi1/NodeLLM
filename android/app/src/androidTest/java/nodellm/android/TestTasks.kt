package nodellm.android

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle

/**
 * Test APK only: one runner for every task, selected by the "task" argument (bench, download). Each task publishes
 * files/bench/<name>.json and finishes the instrumentation; without "task" the caller uses the smoke path.
 */
object TestTasks {
    val names = setOf("bench", "download", "tuning", "device", "verify", "chat", "slider", "poolrace", "knobs", "vision", "imagepreparer", "visiontext", "visionchat", "visionreuse", "visionlibrary", "camera", "toolsprobe", "compaction", "updateprobe")

    fun run(instrumentation: Instrumentation, arguments: Bundle) {
        val task = arguments.getString("task") ?: error("Missing task argument")
        val report = linkedMapOf<String, Any?>("task" to task, "passed" to false)
        try {
            instrumentation.runOnMainSync { }   // Wait for Application.onCreate before reading its runtime.
            val node = (instrumentation.targetContext.applicationContext as NodeApplication).node
            report += when (task) {
                "bench" -> BenchTask.run(instrumentation, arguments)
                "download" -> DownloadSmoke.run(instrumentation, arguments)
                "device" -> when (arguments.getString("mode")) { "stream" -> StreamLoadTask.run(instrumentation, arguments); "placement" -> PlacementTask.run(instrumentation, arguments); "ramaudit" -> RamAuditTask.run(instrumentation, arguments); else -> DeviceTask.run(instrumentation, arguments) }
                "tuning" -> TuningWatch.run(instrumentation.targetContext, node, arguments)
                "verify" -> VerifyCostTask.run(instrumentation, arguments)
                "chat" -> ChatTask.run(instrumentation, arguments)
                "slider" -> SliderLoadTask.run(instrumentation, arguments)
                "poolrace" -> PoolRaceTask.run(instrumentation, arguments)
                "knobs" -> KnobsTask.run(instrumentation, arguments)
                "vision" -> VisionTask.run(instrumentation, arguments)
                "imagepreparer" -> ImagePreparerTask.run(instrumentation)
                "visiontext" -> VisionBaselineTask.run(instrumentation, arguments)
                "visionchat" -> VisionChatTask.run(instrumentation, arguments)
                "visionreuse" -> VisionReuseTask.run(instrumentation, arguments)
                "visionlibrary" -> VisionLibraryTask.run(instrumentation, arguments)
                "camera" -> CameraTask.run(instrumentation)
                "toolsprobe" -> ToolsProbeTask.run(instrumentation, arguments)
                "compaction" -> ToolsProbeTask.compaction(instrumentation, arguments)
                "updateprobe" -> ToolsProbeTask.updateProbe(instrumentation, arguments)
                else -> error("Unknown task $task; expected one of $names")
            }
            report["passed"] = true
        } catch (error: Throwable) {
            report["error"] = error.stackTraceToString()
        }
        BenchEnv.writeReport(instrumentation.targetContext, report, arguments.getString("name") ?: task)
        instrumentation.finish(if (report["passed"] == true) Activity.RESULT_OK else Activity.RESULT_CANCELED, Bundle())
    }
}
