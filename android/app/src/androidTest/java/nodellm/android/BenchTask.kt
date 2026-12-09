package nodellm.android

import android.app.Instrumentation
import android.content.Intent
import android.os.Bundle
import java.io.File

/**
 * Test task: runs [BenchSmoke] after the resident engine of the node is released, so the benchmark is the only native engine
 * in RAM; the app must be restarted by the caller afterwards.
 * Arguments: model (smoke/ or models/ GGUF, read-only), configs (t4b8-F16,...), repeats, pauseMs, decodeTokens.
 */
object BenchTask {
    fun run(instrumentation: Instrumentation, arguments: Bundle): Map<String, Any?> {
        val context = instrumentation.targetContext
        val node = (context.applicationContext as NodeApplication).node
        val report = linkedMapOf<String, Any?>("release" to releaseResidentEngine(instrumentation, node))
        val model = resolveModel(context.filesDir, arguments.getString("model") ?: error("Missing model argument"))
        val configs = BenchSmoke.parse(arguments.getString("configs") ?: error("Missing configs argument"))
        val repeats = arguments.getString("repeats")?.toInt() ?: 5
        val pauseMs = arguments.getString("pauseMs")?.toLong() ?: 20_000L
        val decodeTokens = arguments.getString("decodeTokens")?.toInt() ?: 64
        check(repeats in 1..20 && pauseMs in 0..120_000 && decodeTokens in 1..256) { "Repeats, pause or decode tokens outside the allowed range" }
        report["benchmark"] = BenchSmoke.run(context, model, configs, repeats, pauseMs, decodeTokens)
        return report
    }

    /** Same calls as the node's own Stop path (NodeShutdown), without ending the process: the model memory is released. */
    internal fun releaseResidentEngine(instrumentation: Instrumentation, node: NodeRuntime): Map<String, Any> {
        val before = BenchEnv.memory()
        instrumentation.targetContext.stopService(Intent(instrumentation.targetContext, NodeService::class.java))
        runCatching { node.server?.stop(); node.server = null }
        runCatching { node.engine.close() }
        runCatching { node.backend.close() }
        Thread.sleep(1500)
        return mapOf("nativeHeapBeforeKb" to before["nativeHeapKb"]!!, "nativeHeapAfterKb" to BenchEnv.memory()["nativeHeapKb"]!!)
    }

    /** Only app-private copies (smoke fixtures and the installed library) are readable; nothing is written there. */
    private fun resolveModel(filesDir: File, path: String): File {
        val file = File(filesDir, path).canonicalFile
        val allowed = setOf("smoke", "models").map { File(filesDir, it).canonicalFile }
        require(file.parentFile in allowed && file.isFile && file.name.endsWith(".gguf")) { "Model must be an app-private GGUF under smoke/ or models/" }
        return file
    }
}
