package nodellm.android

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.os.Bundle
import com.google.gson.Gson
import java.io.File

/** Test APK only: exercises user APIs; never unlocks master or selects a production model. */
class SmokeInstrumentation : Instrumentation() {
    private lateinit var arguments: Bundle
    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        this.arguments = arguments ?: Bundle()
        start()
    }

    override fun onStart() {
        // Benchmarks and downloads run through this single runner, selected by the "task" argument.
        if (arguments.getString("task") != null) return TestTasks.run(this, arguments)
        val report = linkedMapOf<String, Any>("passed" to false)
        var activity: MainActivity? = null
        try {
            runOnMainSync { /* Wait for Application.onCreate before reading its runtime. */ }
            val node = (targetContext.applicationContext as NodeApplication).node
            if(arguments.getString("kvCache")=="true") {
                targetContext.startForegroundService(Intent(targetContext, NodeService::class.java))
                report["kvCache"] = KvCacheSmoke.check(node,arguments.getString("kvCacheActive")=="true")
                report["passed"] = true; return finishReport(report)
            }
            if(arguments.getString("modelStorage")=="true") {
                report["modelStorage"] = ModelStorageSmoke.check(node)
                report["passed"] = true; return finishReport(report)
            }
            if(arguments.getString("browser")=="true") {
                report["browser"] = BrowserSmoke.check(targetContext)
                report["passed"] = true; return finishReport(report)
            }
            if(arguments.getString("historyTitle")=="true") {
                report["historyTitle"] = HistoryTitleSmoke.check(node)
                report["passed"] = true; return finishReport(report)
            }
            arguments.getString("repairModel")?.let { name ->
                report["fixtureRecovery"] = FixtureMaintenance.repair(node,name,arguments.getString("repairFixture"))
                report["passed"] = true; return finishReport(report)
            }
            arguments.getString("lan")?.let { action ->
                report["lanFixture"] = if (action == "create") LanFixture.create(node, arguments.getString("lanHistory") == "true") else LanFixture.cleanup(node)
                report["passed"] = true; return finishReport(report)
            }
            val ui = arguments.getString("ui") == "true"
            report["activityTested"] = ui
            if (ui) {
                activity = VisibleActivitySmoke.start(this)
            } else {
                targetContext.startForegroundService(Intent(targetContext, NodeService::class.java))
            }
            val deadline = System.nanoTime() + 30_000_000_000L
            while (node.server == null) {
                check(System.nanoTime() < deadline) { node.status }
                Thread.sleep(100)
            }
            if (arguments.getString("baseline") == "true") { report["samplingBaseline"] = SamplingNumericalSmoke.check(node,true); report["passed"] = true; return finishReport(report) }
            report["https"] = HttpsSmoke.check(node)
            report["serviceStarted"] = true
            report["management"] = ManagementSmoke.check(node)
            report["sandbox"] = SandboxSmoke.check(targetContext)
            report["pythonSandbox"] = PythonSandboxSmoke.check(targetContext)
            report["unicode"] = NativeSmoke.unicode()
            report["webView"] = WebViewSmoke.check(this, node, activity)
            report["protocolTokens"] = ProtocolTokenSmoke.check(node)
            activity?.let { report["visibleUi"] = VisibleActivitySmoke.capture(this, it) }
            arguments.getString("model")?.let { path ->
                val model = File(targetContext.filesDir, path).canonicalFile
                val tests = File(targetContext.filesDir, "smoke").canonicalFile
                require(model.parentFile == tests && model.isFile) { "Model must be an app-private smoke fixture" }
                report["inference"] = NativeSmoke.inference(model)
                report["apiInference"] = NativeApiSmoke.check(node, model)
                report["masterLane"] = MasterLaneSmoke.check(node, model)
                if (arguments.getString("benchmark") == "true") {
                    report["contextNumerical"] = ContextNumericalSmoke.check(model)
                    report["benchmark"] = BackendBenchmark.run(model)
                }
            }
            if (arguments.getString("hub") == "true") report["modelHub"] = ModelHubSmoke.check(node)
            if (arguments.getString("numerical") == "true") report["samplingNumerical"] = SamplingNumericalSmoke.check(node,false)
            if (arguments.getString("rolling") == "true") report["rolling"] = RollingSmoke.check(node)
            report["stablePort"] = StablePortSmoke.check(node)
            if(arguments.getString("pythonTools")=="true")report["pythonConversation"]=PythonConversationSmoke.check(node)
            report["passed"] = true
        } catch (error: Throwable) {
            report["error"] = error.stackTraceToString()
        } finally {
            if(arguments.getString("modelStorage")!="true" && arguments.getString("kvCache")!="true")targetContext.stopService(Intent(targetContext, NodeService::class.java))
        }
        finishReport(report)
    }

    private fun finishReport(report: Map<String, Any>) {
        val directory = File(targetContext.filesDir, "smoke").apply { mkdirs() }
        val output = File(directory, "report.json")
        File(directory, "report.json.partial").apply { writeText(Gson().toJson(report)); check(renameTo(output)) }
        finish(if (report["passed"] == true) Activity.RESULT_OK else Activity.RESULT_CANCELED,
            Bundle().apply { putString("stream", Gson().toJson(report)) })
    }
}
