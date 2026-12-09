package nodellm.android

/** JNI calls for the thread tuner; they act on the handle owned by [NativeBackend] (native/tuning-jni.cpp). */
object NativeTuningJni {
    external fun nativeSetThreads(handle: Long, decode: Int, batch: Int)
    /** Returns [promptMs, promptTokens, decodeMs, decodeTokens] from the timed run, or null when a yield request stopped it. */
    external fun nativeBench(handle: Long, promptTokens: Int, decodeTokens: Int): DoubleArray?
    /** Asks a running measurement to stop at its next token. Safe to call from any thread without the backend lock. */
    external fun nativeRequestBenchYield(requested: Boolean)
    /** Milliseconds of each repetition of a [rows]-token verification batch (after a fixed prefix); null when yielded. */
    external fun nativeVerifyBench(handle: Long, rows: Int, reps: Int): DoubleArray?
}
