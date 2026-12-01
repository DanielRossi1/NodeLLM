package nodellm.gateway

import nodellm.core.ThermalReading

/** Device operations the thread tuner needs; the Android adapter implements them over the loaded native engine. */
interface TuningHost {
    fun setThreads(decode: Int, batch: Int)
    /** Returns [promptMs, promptTokens, decodeMs, decodeTokens] for one synthetic run; the KV cache is cleared afterwards.
     *  An empty array means the run was stopped early because queued work arrived; the caller must not use it as a timing. */
    fun bench(promptTokens: Int, decodeTokens: Int): DoubleArray
    /** Current thermal sample; the adapter may reuse a reading for up to [nodellm.core.TuningThermal.POLL_MILLIS]. */
    fun thermal(): ThermalReading
}
