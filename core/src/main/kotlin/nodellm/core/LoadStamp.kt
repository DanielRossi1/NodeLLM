package nodellm.core

/**
 * Identity of one loaded engine instance: the registry model, the native handle and a counter that rises at every load and close.
 * A handle address can be reused by the allocator after a reload, so the handle alone never proves "same model"; the epoch does.
 */
data class LoadStamp(val registryModelId: String?, val handle: Long, val epoch: Long) {
    /** Throws [TuningGate.MODEL_CHANGED] unless [current] is this very instance. Call it under the backend lock, before touching the handle. */
    fun requireCurrent(current: LoadStamp) { if (current != this || handle == 0L) throw IllegalStateException(TuningGate.MODEL_CHANGED) }
}
