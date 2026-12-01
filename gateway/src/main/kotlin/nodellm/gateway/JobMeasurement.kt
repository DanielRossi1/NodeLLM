package nodellm.gateway

import nodellm.core.GenerationOutcome

/** Wall time excludes queueing; first token means first nonempty text callback, not a decoder probe. */
class JobMeasurement {
    private var started = 0L
    private var first = 0L
    private var model: String? = null
    private var source = "chat"
    fun start(model: String, api: Boolean) {
        this.model = model; source = if (api) "api" else "chat"; started = System.nanoTime()
    }
    fun text(value: String) { if (value.isNotEmpty() && first == 0L) first = System.nanoTime() }
    fun finish(outcome: GenerationOutcome?): ActivitySample? = model?.let {
        ActivitySample(it, source, outcome?.promptTokens?.toLong(), outcome?.completionTokens?.toLong(),
            ((System.nanoTime()-started)/1_000_000).coerceAtLeast(0),
            first.takeIf { stamp -> stamp > 0 }?.let { stamp -> ((stamp-started)/1_000_000).coerceAtLeast(0) })
    }
}
