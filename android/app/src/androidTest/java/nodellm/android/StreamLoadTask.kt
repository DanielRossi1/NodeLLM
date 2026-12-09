package nodellm.android

import android.app.Instrumentation
import android.os.Bundle
import android.os.SystemClock
import nodellm.core.ChatMessage
import nodellm.core.GenerationParameters
import java.io.File

/**
 * Test task "device" mode "stream" (arguments: id of a library model, context, tokens): loads the model through the app's own
 * path (preset streaming on, manual context, planner, loader), measures load time, RSS and free RAM while it decodes greedily,
 * then restores the model's preset (recorded on disk first, so an interrupted run is undone by the next one) and the previously active model. Nothing is deleted.
 */
object StreamLoadTask {
    private fun kb(path: String, key: String): Long = File(path).readLines().firstOrNull { it.startsWith("$key:") }
        ?.filter { it.isDigit() }?.toLongOrNull() ?: -1

    fun run(instrumentation: Instrumentation, arguments: Bundle): Map<String, Any?> {
        val node = (instrumentation.targetContext.applicationContext as NodeApplication).node
        val storage = node.modelStorage
        val id = arguments.getString("id") ?: error("Missing id")
        val context = (arguments.getString("context") ?: "1024").toInt()
        val tokens = (arguments.getString("tokens") ?: "32").toInt()
        val report = linkedMapOf<String, Any?>("id" to id, "context" to context)
        val previous = storage.activeId()
        val restore = StreamLoadRestore(node, id)
        report["recoveredLeftoverPreset"] = restore.recover() // a run killed before its finally block leaves a record; undo it first
        val saved = node.modelPresets.contains(id).let { had -> if (had) storage.preset(id) else null }
        report["previousActive"] = previous
        report["memBeforeKb"] = kb("/proc/meminfo", "MemAvailable")
        restore.remember(saved)
        try {
            val base = storage.preset(id)
            storage.savePreset(id, base.copy(automatic = false, streaming = true, contextSize = context,
                generation = base.generation.copy(maximumTokens = minOf(base.generation.maximumTokens, context - 1))))
            val start = SystemClock.elapsedRealtime()
            storage.load(id)
            report["loadMs"] = SystemClock.elapsedRealtime() - start
            report["loadedStreaming"] = node.backend.loadedStreaming
            report["loadSummary"] = node.backend.loadSummary
            report["memorySnapshot"] = node.backend.memorySnapshot.toString()
            report["rssAfterLoadKb"] = kb("/proc/self/status", "VmRSS")
            report["memAfterLoadKb"] = kb("/proc/meminfo", "MemAvailable")
            val peakBox = LongArray(2) { if (it == 0) 0L else Long.MAX_VALUE }; val running = java.util.concurrent.atomic.AtomicBoolean(true)
            val sampler = Thread { while (running.get()) { peakBox[0] = maxOf(peakBox[0], kb("/proc/self/status", "VmRSS"))
                peakBox[1] = minOf(peakBox[1], kb("/proc/meminfo", "MemAvailable")); Thread.sleep(300) } }.also { it.start() }
            val out = StringBuilder(); val t0 = SystemClock.elapsedRealtime()
            val outcome = node.backend.generate(storage.activeRecord()?.displayName ?: error("No active model"), listOf(ChatMessage("user", "Say hello in Italian in one short sentence. /no_think")),
                GenerationParameters(tokens, 0.0, 1.0, nodeClock = FixedClock.NOW), { false }) { out.append(it) }
            running.set(false); sampler.join()
            val t = outcome.timings
            report += mapOf("wallMs" to SystemClock.elapsedRealtime() - t0, "tokens" to outcome.completionTokens, "decodeMs" to t?.decodeMs,
                "prefillMs" to t?.prefillMs, "decodeTps" to t?.let { (outcome.completionTokens ?: 0) * 1000.0 / maxOf(1, it.decodeMs) },
                "rssPeakKb" to peakBox[0], "memAvailMinKb" to peakBox[1], "text" to out.toString())
        } catch (e: Throwable) { report["error"] = e.toString() }
        finally {
            restore.restore(saved)
            report["presetRestored"] = true
            runCatching { if (previous != null && previous != id) storage.load(previous) else if (previous == null) storage.unload() }
                .onFailure { report["restoreError"] = it.toString() }
            report["activeAfter"] = storage.activeId()
        }
        return report
    }
}
