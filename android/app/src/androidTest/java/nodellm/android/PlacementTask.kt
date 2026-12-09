package nodellm.android

import android.app.Instrumentation
import android.os.Bundle
import android.os.SystemClock
import nodellm.core.ChatMessage
import nodellm.core.GenerationParameters
import android.os.SharedMemory
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Test task "device" mode "placement" (arguments: id, model = file under files/models, placement = resident|plain|block|auto, context, tokens):
 * loads one dense model with the weights placement forced through [PlacementOverride] (resident bypasses the planner and is refused
 * unless MemAvailable exceeds the weights by 1.5 GiB), then decodes greedily three times: first (cold when the caller evicted the file's pages with posix_fadvise first), warm (identical prompt, text must
 * match) and warm with another prompt (prefill speed). Optional ballastMb holds that much non-reclaimable shared memory during the run
 * (random bytes, so zram cannot compress them: a fixture that lowers MemAvailable to study the page-cache limit). MemAvailable below 400000 kB aborts the generation. Nothing persistent is changed;
 * the caller reloads the user's model afterwards.
 */
object PlacementTask {
    private const val FLOOR_KB = 400_000L
    private val prompts = listOf(
        "Spiegami in italiano, in modo dettagliato, perche' il cielo e' blu durante il giorno e rosso al tramonto, citando la diffusione di Rayleigh, " +
            "la lunghezza d'onda della luce, l'atmosfera terrestre e la posizione del sole all'orizzonte. Poi riassumi in una frase. /no_think",
        "Describe in English how a bicycle gearbox works, covering the chain, the derailleur, the sprockets, the cadence and the torque at the " +
            "wheel, then list three common maintenance mistakes and how to avoid them. /no_think")

    private fun kb(key: String): Long = File("/proc/meminfo").readLines().first { it.startsWith("$key:") }.filter { it.isDigit() }.toLong()

    fun run(instrumentation: Instrumentation, arguments: Bundle): Map<String, Any?> {
        val node = (instrumentation.targetContext.applicationContext as NodeApplication).node
        val storage = node.modelStorage
        val id = arguments.getString("id") ?: error("Missing id")
        val file = File(instrumentation.targetContext.filesDir, "models/" + (arguments.getString("model") ?: error("Missing model"))).canonicalFile
        val placement = arguments.getString("placement") ?: "auto"
        val context = (arguments.getString("context") ?: "2048").toInt()
        val tokens = (arguments.getString("tokens") ?: "48").toInt()
        val ballast = (arguments.getString("ballastMb") ?: "0").toInt()
        val noise = ByteArray(1 shl 20).also { java.util.Random(7).nextBytes(it) } // incompressible: zram cannot shrink the ballast
        val held = (0 until ballast / 64).map { SharedMemory.create("placement-ballast", 64 shl 20).also { m -> val b = m.mapReadWrite(); for (i in 0 until 64) { b.position(i shl 20); b.put(noise) } } }
        val report = linkedMapOf<String, Any?>("ballastMb" to ballast, "id" to id, "placement" to placement, "context" to context, "bytes" to file.length())
        val previous = storage.activeId()
        report["previousActive"] = previous
        BenchTask.releaseResidentEngine(instrumentation, node)
        report["memBeforeKb"] = kb("MemAvailable")
        if (placement == "resident" && kb("MemAvailable") * 1024 < file.length() + (3L shl 29)) { report["refused"] = "RESIDENT needs weights + 1.5 GiB free"; return report }
        PlacementOverride.mode = mapOf("plain" to 2, "block" to 3, "prefetch" to 4).getOrDefault(placement, 0)
        try {
            val preset = storage.preset(id)
            val threads = storage.threadsOf(id, preset)
            val start = SystemClock.elapsedRealtime()
            node.backend.load(file, file.name, context, threads.decode, preset.generation, preset.systemPrompt, preset.kvFormat.key, placement != "resident", threads.batch,
                preset.batchFor(placement != "resident"), false, nodellm.core.InferenceDevice.CPU, valueCache = preset.kvFormat.value)
            report["loadMs"] = SystemClock.elapsedRealtime() - start
            report["loadSummary"] = node.backend.loadSummary
            report["memAfterLoadKb"] = kb("MemAvailable")
            val abort = AtomicBoolean(false); val running = AtomicBoolean(true); val minKb = longArrayOf(Long.MAX_VALUE)
            val sampler = Thread { while (running.get()) { minKb[0] = minOf(minKb[0], kb("MemAvailable")); if (minKb[0] < FLOOR_KB) abort.set(true); Thread.sleep(100) } }.also { it.start() }
            val runs = listOf("first" to 0, "warm" to 0, "warmOther" to 1)
            for ((label, prompt) in runs) {
                val out = StringBuilder(); val before = ChatProbe.snapshot()
                val outcome = node.backend.generate(file.name, listOf(ChatMessage("user", prompts[prompt])), GenerationParameters(tokens, 0.0, 1.0, nodeClock = FixedClock.NOW), { abort.get() }) { out.append(it) }
                val t = outcome.timings; val after = ChatProbe.snapshot()
                report[label] = mapOf("promptTokens" to outcome.promptTokens, "tokens" to outcome.completionTokens, "prefillMs" to t?.prefillMs, "decodeMs" to t?.decodeMs,
                    "reused" to t?.reusedTokens, "decodeTps" to t?.let { (outcome.completionTokens ?: 0) * 1000.0 / maxOf(1, it.decodeMs) },
                    "prefillTps" to t?.let { ((outcome.promptTokens ?: 0) - it.reusedTokens) * 1000.0 / maxOf(1, it.prefillMs) },
                    "majorFaults" to after["majorFaults"]!! - before["majorFaults"]!!, "memAvailableKb" to after["memAvailableKb"], "textSha" to out.toString().hashCode(), "text" to out.toString().take(600))
                if (abort.get()) { report["aborted"] = "MemAvailable below $FLOOR_KB kB"; break }
            }
            running.set(false); sampler.join()
            report["memAvailMinKb"] = minKb[0]
        } catch (e: Throwable) { report["error"] = e.toString() }
        finally {
            PlacementOverride.mode = 0
            held.forEach { it.close() }
            runCatching { node.backend.close() }
            runCatching { if (previous != null) storage.load(previous) }.onFailure { report["restoreError"] = it.toString() }
            report["activeAfter"] = storage.activeId()
        }
        return report
    }
}
