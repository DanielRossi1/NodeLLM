package nodellm.android

import android.app.Instrumentation
import android.os.Bundle
import android.os.SystemClock
import nodellm.core.ChatMessage
import nodellm.core.GenerationParameters
import nodellm.core.KvFormat
import nodellm.core.LoadPlanner
import nodellm.core.ModelDescriptor
import nodellm.core.ModelMemory
import nodellm.core.RuntimeLimits
import java.io.File

/**
 * Test task "device" mode "ramaudit" (arguments: id, contexts = comma list, force = plan|mmap|resident, tokens): for each context
 * records the app's own RAM estimate for the model (weights, KV, reserve, verdict, planner decision), loads the model with that
 * decision (never touching presets or the library), generates a few tokens and reports /proc/self memory after the load and after the
 * generation (RSS split into anonymous / file / shared, PSS, VmHWM reset before each load). llama.cpp buffer sizes are read from logcat
 * by the caller. The user's active model is reloaded at the end. force=mmap forces a mapped load when the planner refuses (measurement only).
 */
object RamAuditTask {
    private val prompt = (1..12).joinToString(" ") { "Sentence $it of the filler text keeps the prompt a few hundred tokens long." } + " Say hello in one short sentence. /no_think"

    private fun fields(path: String, names: Set<String>): Map<String, Long> = File(path).readLines().mapNotNull { line ->
        val key = line.substringBefore(':'); if (key in names) key to line.substringAfter(':').filter { it.isDigit() }.toLong() else null }.toMap()

    /** Process memory in kB: smaps_rollup (Rss, Pss and their anon/file/shmem parts) and status (VmHWM, RssAnon, RssFile, RssShmem, Swap). */
    private fun process(): Map<String, Long> =
        fields("/proc/self/smaps_rollup", setOf("Rss", "Pss", "Pss_Anon", "Pss_File", "Pss_Shmem", "Swap", "SwapPss")) +
            fields("/proc/self/status", setOf("VmHWM", "VmRSS", "RssAnon", "RssFile", "RssShmem")) + fields("/proc/meminfo", setOf("MemAvailable", "Cached"))

    private fun estimate(descriptor: ModelDescriptor, context: Int, available: Long, total: Long, format: KvFormat): Map<String, Any?> {
        val memory = ModelMemory.estimate(descriptor, context, available, true, format, totalBytes = total)
        val plan = runCatching { LoadPlanner.plan(descriptor, format, available, total, null, false, context, false) }
        return mapOf("weights" to descriptor.bytes, "kv" to descriptor.kvBytes(context, format), "reserve" to RuntimeLimits.RUNTIME_MARGIN_BYTES,
            "required" to memory.estimatedRequiredBytes, "verdict" to memory.fit, "budget" to memory.budgetBytes, "streamCharge" to nodellm.core.StreamLayout.charge(descriptor.streamLayout),
            "streamRequired" to memory.streamRequiredBytes, "maxContextEstimate" to memory.maximumContextTokens,
            "plan" to (plan.getOrNull()?.let { "streamed=${it.streamed}" } ?: ("REFUSED: " + plan.exceptionOrNull()?.message)))
    }

    fun run(instrumentation: Instrumentation, arguments: Bundle): Map<String, Any?> {
        val node = (instrumentation.targetContext.applicationContext as NodeApplication).node
        val storage = node.modelStorage
        val id = arguments.getString("id") ?: error("Missing id")
        val force = arguments.getString("force") ?: "plan"
        val tokens = (arguments.getString("tokens") ?: "16").toInt()
        val file = storage.registry.file(id); val descriptor = ModelDescriptor.inspect(file)
        val preset = storage.preset(id); val format = preset.kvFormat
        val previous = storage.activeId()
        val report = linkedMapOf<String, Any?>("id" to id, "file" to file.name, "bytes" to file.length(), "architecture" to descriptor.architecture, "previousActive" to previous,
            "kvFormat" to format.label, "threads" to storage.threadsOf(id, preset).decode)
        val runs = mutableListOf<Map<String, Any?>>(); report["runs"] = runs
        try {
            for (context in (arguments.getString("contexts") ?: "2048").split(",").map { it.trim().toInt() }) {
                val run = linkedMapOf<String, Any?>("context" to context); runs += run
                runCatching { node.backend.close() }; Thread.sleep(1500)   // the node's engine worker stays alive so the final reload works
                val available = storage.availableRam(); val total = storage.totalRam()
                run["marker"] = "RAMAUDIT ${file.name} ctx=$context"; run["availMemBytes"] = available; run["totalMemBytes"] = total
                run["estimate"] = estimate(descriptor, context, available, total, format)
                val plan = runCatching { LoadPlanner.plan(descriptor, format, available, total, null, false, context, false) }.getOrNull()
                if (plan == null && force == "plan") { run["skipped"] = "planner refused"; continue }
                val streamed = when (force) { "mmap" -> true; "resident" -> false; else -> plan!!.streamed }
                run["loadedStreamed"] = streamed; run["before"] = process()
                File("/proc/self/clear_refs").runCatching { writeText("5") }
                val start = SystemClock.elapsedRealtime()
                android.util.Log.i("NodeLLM-ramaudit", "BEGIN ${file.name} ctx=$context streamed=$streamed")
                try {
                    node.backend.load(file, file.name, context, storage.threadsOf(id, preset).decode, preset.generation.copy(maximumTokens = minOf(preset.generation.maximumTokens, context / 2)),
                        preset.systemPrompt, format.key, streamed, storage.threadsOf(id, preset).batch, preset.batchFor(streamed), false, nodellm.core.InferenceDevice.CPU, valueCache = format.value)
                } catch (e: Throwable) { run["loadError"] = e.toString(); continue }
                run["loadMs"] = SystemClock.elapsedRealtime() - start; run["afterLoad"] = process(); run["loadSummary"] = node.backend.loadSummary
                val out = StringBuilder()
                val outcome = node.backend.generate(file.name, listOf(ChatMessage("user", prompt)), GenerationParameters(tokens, 0.0, 1.0, nodeClock = FixedClock.NOW), { false }) { out.append(it) }
                run["afterGenerate"] = process(); run["promptTokens"] = outcome.promptTokens; run["completionTokens"] = outcome.completionTokens
                run["memorySnapshot"] = node.backend.memorySnapshot; run["text"] = out.toString().take(80)
                android.util.Log.i("NodeLLM-ramaudit", "END ${file.name} ctx=$context")
            }
        } catch (e: Throwable) { report["error"] = e.toString() }
        finally {
            runCatching { node.backend.close() }
            runCatching { if (previous != null) storage.load(previous) }.onFailure { report["restoreError"] = it.toString() }
            report["activeAfter"] = storage.activeId()
        }
        return report
    }
}
