package nodellm.android

import android.app.Instrumentation
import android.os.Bundle
import android.os.SystemClock
import nodellm.core.ChatMessage
import nodellm.core.DeviceChoice
import nodellm.core.GenerationParameters
import nodellm.core.GpuProbe
import nodellm.core.GpuSelfTestResult
import nodellm.core.GpuSelfTestVerdict
import nodellm.core.InferenceDevice
import nodellm.core.NativeSelfTest
import java.io.File

/**
 * Test task "device" (arguments: model under files/models or files/smoke, mode gpu|decode, context, runs, tokens).
 * gpu: probe, the app's own native self-test on that GGUF, the offer/block logic and the device setting round trip.
 * decode: greedy chat and code prompts with the MTP drafter on and off, text identity and native timings.
 * The resident engine is released first; the caller restarts the app afterwards. No product preference is left changed.
 */
object DeviceTask {
    private const val MAX_BATTERY_C = 35.0
    private val prompts = mapOf(
        "chat" to "Spiegami in italiano, in un paragrafo, perche' il cielo e' blu e il tramonto e' rosso. /no_think",
        "code" to "Write a Python function that merges overlapping intervals, with a docstring and two tests. /no_think",
        "json" to "Return only a JSON array of 12 objects describing fictional books, each with the keys \"title\", \"author\", \"year\" and \"genres\" (an array of two strings). /no_think")

    fun run(instrumentation: Instrumentation, arguments: Bundle): Map<String, Any?> {
        val node = (instrumentation.targetContext.applicationContext as NodeApplication).node
        val report = linkedMapOf<String, Any?>("release" to BenchTask.releaseResidentEngine(instrumentation, node))
        val file = File(instrumentation.targetContext.filesDir, arguments.getString("model") ?: error("Missing model")).canonicalFile
        require(file.isFile && file.name.endsWith(".gguf") && file.parentFile?.name in setOf("models", "smoke")) { "Model must be an app-private GGUF" }
        check(file.length() * 10 <= node.modelStorage.availableRam() * 6) { "Model exceeds 60% of free RAM" }
        report["model"] = file.name
        when (arguments.getString("mode")) {
            "gpu" -> report += gpu(node, file)
            "decode" -> report += decode(instrumentation, file, arguments)
            else -> error("mode must be gpu or decode")
        }
        return report
    }

    private fun gpu(node: NodeRuntime, file: File): Map<String, Any?> {
        val probe = node.gpu.probe()
        val out = linkedMapOf<String, Any?>("probe" to probe.toString(), "settingBefore" to node.gpu.selected().name)
        val pass = GpuSelfTestResult("k", true, null, 1.0, 1.0, 1.0, 1.0, 32, 32)
        out["blockedWithoutTest"] = DeviceChoice.blocked(probe, null)
        out["blockedFailed"] = DeviceChoice.blocked(probe, pass.copy(passed = false, reason = "fixture"))
        out["blockedPassed"] = DeviceChoice.blocked(probe, pass)
        if (!probe.available) return out + ("verdict" to "GPU unavailable: CPU stays")
        val threads = 4
        val raw = GpuSelfTestNative.nativeRun(file.absolutePath.toByteArray(), threads, 200, 32)
        val result = GpuSelfTestVerdict.judge(NativeSelfTest.parse(raw), "device-task", System.currentTimeMillis())
        out["selfTest"] = result.toString()
        out["offeredAfterRealTest"] = DeviceChoice.blocked(probe, result) == null
        val before = node.gpu.selected()
        InferenceDeviceSetting.save(node.preferences, InferenceDevice.CPU)
        out["settingRestored"] = node.gpu.selected() == InferenceDevice.CPU
        InferenceDeviceSetting.save(node.preferences, before)
        out["settingAfter"] = node.gpu.selected().name
        return out
    }

    private fun decode(instrumentation: Instrumentation, file: File, arguments: Bundle): Map<String, Any?> {
        val context = instrumentation.targetContext
        val contextSize = (arguments.getString("context") ?: "2048").toInt().also { check(it in 1024..4096) }
        val runs = (arguments.getString("runs") ?: "3").toInt()
        val tokens = (arguments.getString("tokens") ?: "128").toInt()
        val results = linkedMapOf<String, Any?>("context" to contextSize, "tokens" to tokens)
        val threadsBatch = (arguments.getString("threadsBatch") ?: "4").toInt().also { check(it in 1..8) }
        val modes = when (arguments.getString("mtp") ?: "both") { "off" -> listOf(false); "on" -> listOf(true); else -> listOf(false, true) }
        results["threadsBatch"] = threadsBatch
        for (mtp in modes) {
            val backend = NativeBackend()
            try {
                backend.load(file, "device", contextSize, 4, threadsBatch = threadsBatch, mtpDrafts = mtp)
                results["loadSummary-mtp=$mtp"] = backend.loadSummary
                for ((name, text) in prompts) {
                    val texts = mutableSetOf<String>()
                    val rates = (0..runs).map { run ->
                        check((BenchEnv.batteryC(context) ?: 0.0) < MAX_BATTERY_C) { "Battery over $MAX_BATTERY_C C" }
                        val out = StringBuilder()
                        val start = SystemClock.elapsedRealtime()
                        val outcome = backend.generate("device", listOf(ChatMessage("user", text)), GenerationParameters(tokens, 0.0, 1.0, nodeClock = FixedClock.NOW), { false }) { out.append(it) }
                        val timings = outcome.timings
                        if (run > 0) texts += out.toString()
                        mapOf("run" to run, "warmup" to (run == 0), "tokens" to outcome.completionTokens, "decodeMs" to timings?.decodeMs,
                            "prefillMs" to timings?.prefillMs, "wallMs" to SystemClock.elapsedRealtime() - start,
                            "decodeTps" to timings?.let { (outcome.completionTokens ?: 0) * 1000.0 / maxOf(1, it.decodeMs) },
                            "batteryC" to BenchEnv.batteryC(context), "text" to out.toString())
                    }
                    results["mtp=$mtp/$name"] = mapOf("runs" to rates, "distinctTexts" to texts.size, "firstTextHash" to texts.firstOrNull()?.hashCode())
                }
            } finally { backend.close() }
        }
        return results
    }
}
