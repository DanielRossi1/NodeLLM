package nodellm.android

import android.os.SystemClock
import android.util.Log
import nodellm.core.FinishReason
import nodellm.core.PrefixSignature
import nodellm.core.PrefixWarmupChoice
import nodellm.core.PrefixWarmupPolicy
import nodellm.core.PrefixWarmupSchedule
import nodellm.core.PrefixWarmupSource
import nodellm.gateway.DefaultChatTools
import nodellm.gateway.PersonalTurn

/**
 * Background prefix warm-up after a model load. It starts at once (no wait for an empty queue) and replays the master's chat
 * prefix under the inference lock: the saved chat signature while it matches the current settings, else the current
 * settings. It stops when the model changes, a switch begins, a client or the master request is queued (at the next
 * batch, so the request is never held behind it), or it runs past its limit. A warm-up that stopped before the boundary
 * saves nothing; the request computes the same prefix and saves the snapshot itself.
 */
class PrefixWarmup(private val node: NodeRuntime) {
    private val running = java.util.concurrent.atomic.AtomicBoolean(false)
    /** Returns at once. [handle] is the engine that was just loaded: a warm-up never outlives it. */
    fun afterLoad() {
        val handle = node.backend.handle
        // Marked before the thread starts, so the thread tuner never starts a sweep between the load and the warm-up.
        running.set(true)
        Thread({
            try { runCatching { warm(handle) }.onFailure { Log.w(TAG, "Prefix warm-up failed: ${it.message}") } }
            finally { running.set(false) }
        }, "nodellm-prefix-warmup").apply { isDaemon = true; start() }
    }

    /** True from the load until the warm-up thread ends; the thread tuner waits meanwhile (the warm-up runs outside the request queue). */
    fun inProgress(): Boolean = running.get()

    /** The chat prefix first, then the newest Work prefix of this master; both share one [PrefixWarmupPolicy] time budget. */
    private fun warm(handle: Long) {
        val tools = DefaultChatTools.offered(node.toolBroker, node.master, node.backend.models.firstOrNull())
        // The skill selection of a turn without requested skills, as ConversationRoutes derives it: the warm-up must not use a different one.
        val skillsUsable = nodellm.gateway.BuiltinSkills.NAME in tools.map { it.name }
        val current = node.backend.prefix.synthesize(PersonalTurn.defaultMaster(node.workspace, node.master,
            { identity -> node.skillText(identity, node.skillRoutes.selection(identity, null, skillsUsable)) },
            tools, node.backend.models.firstOrNull()?.toolProtocol))
            ?: run { Log.i(TAG, "Prefix warm-up skipped: no model is loaded"); return }
        while (node.engine.switchingModel()) Thread.sleep(POLL_MILLIS) // the load that started this finishes first
        if (node.backend.handle != handle) { Log.i(TAG, "Prefix warm-up skipped: the model changed before it started"); return }
        val (chat, source) = PrefixWarmupChoice.choose(node.backend.prefix.savedSignature(), current)
        warmOne(handle, chat, source)
        val savedWork = node.backend.prefix.savedWorkSignatures()
        val work = PrefixWarmupChoice.chooseWork(savedWork, current)
        if (work == null) { Log.i(TAG, PrefixWarmupChoice.workSkipLine(savedWork.size)); return }
        warmOne(handle, work, PrefixWarmupSource.SAVED, kind = WORK_KIND)
    }

    /**
     * Runs the progressive warm-up of one signature: chunks of [PrefixWarmupSchedule.CHUNK_TOKENS], each saved by the engine.
     * A stop (a queued request, a model change, a chunk over its rate-derived limit) keeps the chunks already saved.
     */
    private fun warmOne(handle: Long, signature: PrefixSignature, source: PrefixWarmupSource, kind: String? = null) {
        // The chat log lines keep their format; a Work warm-up is tagged so both kinds can be read apart in logcat.
        val tag = if (kind == null) "Prefix warm-up" else "Prefix warm-up kind=$kind"
        Log.i(TAG, "Prefix warm-up signature: kind=${PrefixSignature.kindOf(signature.tools, signature.builtinTools, signature.externalServers)} source=${source.name.lowercase()}")
        val streamed = node.backend.loadedStreaming
        if (!PrefixWarmupPolicy.allowed(streamed, signature.promptTokens, signature.rate)) {
            Log.i(TAG, "$tag skipped: streamed model, rate ${signature.rate.tokens} tokens in ${signature.rate.millis} ms (not trusted or too slow)")
            return
        }
        if (node.backend.handle != handle) { Log.i(TAG, "$tag skipped: the model changed"); return }
        if (node.backend.requestWaiting()) { Log.i(TAG, "$tag skipped: a request is waiting"); return }
        val started = SystemClock.elapsedRealtime()
        var last: PrefixCacheSupport.Report? = null
        val result = PrefixWarmupSchedule.run(signature.promptTokens, signature.rate) { target, limit ->
            val (chunk, report) = warmChunk(handle, signature, target, limit)
            last = report ?: last
            chunk
        }
        // The chunks that finished measured this device: the next warm-up of this model derives its limits from the stored rate.
        if (result.rate != signature.rate) node.backend.prefix.recordWarmUpRate(signature, result.rate)
        val timings = last?.outcome?.timings
        val prefixSource = when (timings?.prefixSource) { 1 -> "ram"; 2 -> "disk"; 0 -> if (result.boundary > 0) "built" else "none"; else -> "none" }
        val elapsed = SystemClock.elapsedRealtime() - started
        if (result.stopped != null) { Log.i(TAG, "$tag ${PrefixWarmupPolicy.stoppedLine(result.stopped, result.boundary)} ms=$elapsed source=$prefixSource"); return }
        if (kind == null) Log.i(TAG, "Prefix warm-up done: planned ${result.boundary} prefix tokens of ${last?.promptTokens ?: 0}, " +
            "source=$prefixSource, ms=$elapsed, reused=${timings?.reusedTokens ?: 0}")
        else Log.i(TAG, "$tag done tokens=${result.boundary} ms=$elapsed source=$prefixSource reused=${timings?.reusedTokens ?: 0}")
    }

    /** One chunk under the inference lock; the stop reason is polled between batches. Null report when no model is loaded. */
    private fun warmChunk(handle: Long, signature: PrefixSignature, target: Int, limit: Long):
        Pair<PrefixWarmupSchedule.Chunk, PrefixCacheSupport.Report?> {
        val started = SystemClock.elapsedRealtime()
        var stopped: String? = null
        var polls = 0
        val report = node.backend.prefix.warm(signature, target) {
            // The first poll comes before the chunk's first batch, so free RAM is judged once, before the chunk starts. A saved
            // copy restored from disk decodes nothing and never polls, so a warm cache is not held back by memory.
            if (stopped == null) stopped = PrefixWarmupPolicy.stopReason(SystemClock.elapsedRealtime() - started,
                node.backend.handle != handle, node.engine.switchingModel(), node.backend.requestWaiting(), limit,
                memoryLow = polls == 0 && PrefixWarmupPolicy.lowMemory(node.modelStorage.availableRam()))
            polls++
            stopped != null
        } ?: return PrefixWarmupSchedule.Chunk(0, "no-model") to null
        // The engine stopped the chunk for memory (KV growth guard): its prefix is not saved, so the chunk does not count as planned.
        if (report.outcome.reason == FinishReason.LOW_MEMORY) return PrefixWarmupSchedule.Chunk(0, PrefixWarmupPolicy.LOW_MEMORY) to report
        val cancelled = report.outcome.reason == FinishReason.CANCELLED
        Log.i(TAG, "Prefix warm-up chunk target=$target limit=${limit}ms planned=${report.prefixTokens} " +
            "ms=${SystemClock.elapsedRealtime() - started} cancelled=$cancelled")
        val timings = report.outcome.timings
        return PrefixWarmupSchedule.Chunk(report.prefixTokens, if (cancelled) stopped ?: "cancelled" else null,
            timings?.reusedTokens ?: 0, timings?.prefillMs ?: 0) to report
    }

    private companion object {
        const val TAG = "NodeLLM"
        const val POLL_MILLIS = 20L
        const val WORK_KIND = "work"
    }
}
