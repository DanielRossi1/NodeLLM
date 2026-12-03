package nodellm.android

/** JNI of parallel lanes (native/slot-jni.cpp, docs/continuous-batching.md); called only by NativeBackend. */
internal object NativeBatchJni {
    /** Replaces the loaded engine's context with one holding the master lane and [clients] lanes of [slotContext] tokens. */
    external fun nativeConfigureParallel(handle: Long, clients: Int, slotContext: Int)
    /** One request in the master lane ([master]) or a free client lane, on the calling thread; same ints as nativeGenerate. */
    external fun nativeGenerateSlot(handle: Long, roles: Array<ByteArray>, contents: Array<ByteArray>, sink: TokenSink,
                                    request: NativeGenerateRequest, master: Boolean): IntArray
    /** [clients, slot context, busy lanes, live slots, steps, tokens, sampled tokens, max sampled per step, sampled t/s x1000]. */
    external fun nativeParallelStats(handle: Long): LongArray?

    /** Status view of the lanes; empty when parallel requests are off. */
    fun view(values: LongArray?, reason: String?): Map<String, Any?> = if (values == null || values.size < 9)
        reason?.let { mapOf("parallelReason" to it) }.orEmpty()
    else linkedMapOf("parallelClients" to values[0], "parallelSlotContext" to values[1], "parallelBusyLanes" to values[2],
        "parallelSteps" to values[4], "parallelStepTokens" to values[5], "parallelSampledTokens" to values[6],
        "parallelMaxPerStep" to values[7], "parallelTokensPerSecond" to values[8] / 1000.0, "parallelReason" to reason)
}
