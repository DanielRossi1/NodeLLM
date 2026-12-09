package nodellm.android

import android.os.SystemClock
import android.util.Log
import nodellm.core.FinishReason
import nodellm.core.PrefixSignature
import nodellm.core.PrefixWarmupChoice
import nodellm.core.PrefixWarmupSource
import nodellm.core.PrefixWarmupPolicy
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
        val started = SystemClock.elapsedRealtime()
        val (chat, source) = PrefixWarmupChoice.choose(node.backend.prefix.savedSignature(), current)
        warmOne(handle, chat, source, started)
        val savedWork = node.backend.prefix.savedWorkSignatures()
        val work = PrefixWarmupChoice.chooseWork(savedWork, current)
        if (work == null) { Log.i(TAG, PrefixWarmupChoice.workSkipLine(savedWork.size)); return }
        warmOne(handle, work, PrefixWarmupSource.SAVED, started, kind = WORK_KIND)
    }

    private fun warmOne(handle: Long, signature: PrefixSignature, source: PrefixWarmupSource, started: Long, kind: String? = null) {
        // The chat log lines keep their format; a Work warm-up is tagged so both kinds can be read apart in logcat.
        val tag = if (kind == null) "Prefix warm-up" else "Prefix warm-up kind=$kind"
        Log.i(TAG, "Prefix warm-up signature: kind=${PrefixSignature.kindOf(signature.tools)} source=${source.name.lowercase()}")
        val streamed = node.backend.loadedStreaming
        if (!PrefixWarmupPolicy.allowed(streamed, signature.promptTokens, signature.prefillMillis)) {
            Log.i(TAG, "$tag skipped: streamed model, prefill of ${signature.prefillMillis} ms (0 when not measured yet)")
            return
        }
        if (node.backend.handle != handle) { Log.i(TAG, "$tag skipped: the model changed"); return }
        if (node.backend.requestWaiting()) { Log.i(TAG, "$tag skipped: a request is waiting"); return }
        var stopped: String? = null
        val report = node.backend.prefix.warm(signature) {
            if (stopped == null) stopped = PrefixWarmupPolicy.stopReason(SystemClock.elapsedRealtime() - started,
                node.backend.handle != handle, node.engine.switchingModel(), node.backend.requestWaiting())
            stopped != null
        }
        if (report == null) { Log.i(TAG, "$tag skipped: no model is loaded"); return }
        val timings = report.outcome.timings
        val prefixSource = when (timings?.prefixSource) { 1 -> "ram"; 2 -> "disk"; 0 -> if (report.prefixTokens > 0) "built" else "none"; else -> "none" }
        val elapsed = SystemClock.elapsedRealtime() - started
        val cancelled = report.outcome.reason == FinishReason.CANCELLED
        val result = if (cancelled) "stopped (${stopped ?: "cancelled"})" else "done"
        if (kind == null) Log.i(TAG, "Prefix warm-up $result: planned ${report.prefixTokens} prefix tokens of ${report.promptTokens}, " +
            "source=$prefixSource, ms=$elapsed, reused=${timings?.reusedTokens ?: 0}")
        else Log.i(TAG, "$tag $result tokens=${report.prefixTokens} ms=$elapsed source=$prefixSource reused=${timings?.reusedTokens ?: 0}")
    }

    private companion object {
        const val TAG = "NodeLLM"
        const val POLL_MILLIS = 20L
        const val WORK_KIND = "work"
    }
}
