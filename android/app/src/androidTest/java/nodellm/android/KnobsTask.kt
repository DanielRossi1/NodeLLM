package nodellm.android

import android.app.Instrumentation
import android.os.Bundle
import android.os.SystemClock
import android.system.Os
import nodellm.core.ChatMessage
import nodellm.core.GenerationParameters
import java.security.MessageDigest

/**
 * Test task "knobs" (arguments: id, mode = reasoning | poll | ubatch, prompt = puzzle | easy | code | essay, arms = comma list, reps, tokens, context, coolC):
 * measures one engine knob, arms interleaved (A B A B ...), greedy and with the model's own preset otherwise. The preset is
 * restored byte for byte and the model reloaded afterwards. Arms: reasoning (any label; a regression run of the shipped
 * behaviour, drafts inside the reasoning block, compare "sha" with an earlier run), poll "50"/"0" (ggml threadpool poll level, NODELLM_TEST_POLL), ubatch "128"/"256"/"512"
 * (n_batch = n_ubatch of the resident load). The pool and the batch sizes are fixed at load, so poll and ubatch reload per run.
 */
object KnobsTask {
    private val puzzle = "Four friends Ada, Bruno, Carla and Dario each own one pet (cat, dog, fish, bird) and live in one of four houses in a row. " +
        "Ada does not own the cat or the dog. Bruno lives next to the fish owner and left of Carla. The bird owner lives in the last house. " +
        "Dario lives in the first house. Carla does not own the fish. Work out who owns which pet and where everybody lives, checking every clue."
    private val essay = "Write a long, detailed essay in English about the history of the bicycle, from the draisine to modern gravel bikes. /no_think"

    private val easy = "Is 391 a prime number? Think briefly, then answer in one sentence."
    private val code = "Write a Python function that merges overlapping intervals, with a short docstring and two usage examples. Reason about edge cases first."

    private fun filler(): String = (1..90).joinToString(" ") { "Entry $it: the item number $it of the catalogue is stored in shelf ${it % 7} and was inspected on day ${it * 3}." }

    fun run(instrumentation: Instrumentation, arguments: Bundle): Map<String, Any?> {
        val context = instrumentation.targetContext
        val node = (context.applicationContext as NodeApplication).node
        val storage = node.modelStorage
        val id = arguments.getString("id") ?: error("Missing id")
        val mode = arguments.getString("mode") ?: error("Missing mode")
        val arms = (arguments.getString("arms") ?: error("Missing arms")).split(",")
        val reps = (arguments.getString("reps") ?: "3").toInt()
        val tokens = (arguments.getString("tokens") ?: if (mode == "ubatch") "48" else "1024").toInt()
        val ctx = (arguments.getString("context") ?: "4096").toInt()
        val coolC = (arguments.getString("coolC") ?: "40").toDouble()
        check(mode in setOf("reasoning", "poll", "ubatch") && reps in 1..10 && tokens in 16..2048)
        val saved = storage.preset(id); val hadPreset = node.modelPresets.contains(id)
        val report = linkedMapOf<String, Any?>("id" to id, "mode" to mode, "arms" to arms, "tokens" to tokens, "context" to ctx)
        val runs = mutableListOf<Map<String, Any?>>(); report["runs"] = runs
        try {
            var loadedFor: String? = null
            for (rep in 1..reps) for (arm in arms) {
                setKnob(mode, arm)
                val key = if (mode == "reasoning") "once" else "$arm#$rep"
                if (loadedFor != key) {
                    val batch = if (mode == "ubatch") arm.toInt() else 0
                    storage.savePreset(id, saved.copy(automatic = false, contextSize = ctx, streaming = false, weightsInRam = false,
                        batchSize = batch, microBatchSize = batch, generation = saved.generation.copy(maximumTokens = minOf(saved.generation.maximumTokens, ctx / 2))))
                    storage.load(id); loadedFor = key
                    if (rep == 1 && report["loadSummary"] == null) report["loadSummary"] = node.backend.loadSummary.toString()
                }
                val waited = cool(context, coolC)
                runs += measure(node, context, arguments.getString("prompt") ?: if (mode == "poll") "essay" else "puzzle", mode, arm, rep, tokens) + ("coolWaitMs" to waited)
            }
        } finally {
            Os.unsetenv("NODELLM_TEST_POLL")
            if (hadPreset) storage.savePreset(id, saved) else node.modelPresets.remove(id)
            report["presetRestored"] = storage.preset(id) == saved
            runCatching { storage.load(id) }.onFailure { report["restoreError"] = it.toString() }
        }
        return report
    }

    private fun setKnob(mode: String, arm: String) {
        Os.unsetenv("NODELLM_TEST_POLL")
        if (mode == "poll") Os.setenv("NODELLM_TEST_POLL", arm, true)
    }

    private fun cool(context: android.content.Context, limit: Double): Long {
        val start = SystemClock.elapsedRealtime()
        while (SystemClock.elapsedRealtime() - start < 600_000 && maxOf(BenchEnv.batteryC(context) ?: 0.0, BenchEnv.cpuThermalC() ?: 0.0) > limit) Thread.sleep(15_000)
        return SystemClock.elapsedRealtime() - start
    }

    private fun measure(node: NodeRuntime, app: android.content.Context, prompt: String, mode: String, arm: String, rep: Int, tokens: Int): Map<String, Any?> {
        val model = node.backend.models.first().id
        val named = mapOf("puzzle" to puzzle, "easy" to easy, "code" to code, "essay" to essay)
        val text = if (mode == "ubatch") filler() + " How many entries are there? Answer with a number. /no_think" else named[prompt] ?: error("Unknown prompt $prompt")
        val effort = if (prompt == "puzzle" || prompt == "easy" || prompt == "code") "high" else "low"
        val stamps = mutableListOf<Long>(); var closeAt = -1; val out = StringBuilder()
        val tempBefore = listOf(BenchEnv.batteryC(app), BenchEnv.cpuThermalC())
        val outcome = node.backend.generate(model, listOf(ChatMessage("user", text)), GenerationParameters(tokens, 0.0, 1.0, thinkingEffort = effort, nodeClock = FixedClock.NOW), { false }) { piece ->
            stamps += SystemClock.elapsedRealtimeNanos(); out.append(piece)
            if (closeAt < 0 && out.contains("</think>")) closeAt = stamps.size
        }
        val t = outcome.timings; val gaps = stamps.zipWithNext { a, b -> (b - a) / 1e6 }.sorted()
        val reasoningTps = if (closeAt > 2) (closeAt - 2) * 1e9 / (stamps[closeAt - 1] - stamps[0]) else null
        return mapOf("arm" to arm, "rep" to rep, "promptTokens" to outcome.promptTokens, "tokens" to outcome.completionTokens, "reasoningTokens" to t?.reasoningTokens,
            "reused" to t?.reusedTokens, "prefillMs" to t?.prefillMs, "decodeMs" to t?.decodeMs,
            "decodeTps" to t?.let { (outcome.completionTokens ?: 0) * 1000.0 / maxOf(1, it.decodeMs) },
            "prefillTps" to t?.let { ((outcome.promptTokens ?: 0) - it.reusedTokens) * 1000.0 / maxOf(1, it.prefillMs) },
            "reasoningPhaseTps" to reasoningTps, "gapMedianMs" to gaps.getOrNull(gaps.size / 2), "gapP90Ms" to gaps.getOrNull(gaps.size * 9 / 10),
            "finish" to outcome.reason.name, "sha" to MessageDigest.getInstance("SHA-256").digest(out.toString().toByteArray()).joinToString("") { "%02x".format(it) }.take(16),
            "tempBeforeBatteryCpu" to tempBefore, "tempAfterBatteryCpu" to listOf(BenchEnv.batteryC(app), BenchEnv.cpuThermalC()), "text" to out.toString())
    }
}
