package nodellm.gateway

/** Receives the chunks the native synthesis produces. Return false to stop it. Called from the native call, on its thread. */
fun interface TtsChunkSink { fun onChunk(samples: FloatArray): Boolean }

/** Paths of the files of one Supertonic-family voice package, as the engine configuration needs them. */
data class SupertonicFiles(val durationPredictor: String, val textEncoder: String, val vectorEstimator: String, val vocoder: String,
                           val config: String, val unicodeIndexer: String, val voiceStyle: String)

/**
 * The sherpa-onnx C API through libnodellm-speech (native/speech-onnx): the same JNI library serves Android and the desktop host.
 * Loading it is platform work done behind [NativeLibraryLoader] (the host calls System.load with an absolute path, Android
 * System.loadLibrary). Handles are opaque engine pointers owned by a [NativeHandleGuard]. CPU only; no accelerator is claimed.
 */
class SherpaRuntime {
    private external fun nativeCreateSupertonic(durationPredictor: String, textEncoder: String, vectorEstimator: String, vocoder: String,
                                                config: String, unicodeIndexer: String, voiceStyle: String, threads: Int, cpuMask: Long): Long
    private external fun nativeFree(handle: Long)
    private external fun nativeCancel(handle: Long)
    private external fun nativeSampleRate(handle: Long): Int
    private external fun nativeSpeakers(handle: Long): Int
    private external fun nativeRuntimeInfo(): String
    /** 0 = finished, 1 = stopped by [nativeCancel] or by the sink. Throws IllegalStateException when the engine fails. */
    private external fun nativeSynthesize(handle: Long, text: String, language: String, speaker: Int, speed: Float, steps: Int,
                                          maxChunkChars: Int, sink: TtsChunkSink): Int

    private val handles = NativeHandleGuard(free = { nativeFree(it) }, interrupt = { nativeCancel(it) })
    @Volatile var sampleRate: Int = 0; private set
    @Volatile var speakers: Int = 0; private set

    fun runtimeInfo(): String { requireAvailable(); return nativeRuntimeInfo() }

    /** [cpuMask]: bit i = logical CPU i may run the engine's threads; 0 = unrestricted (the scheduler places them). */
    @Synchronized fun loadSupertonic(files: SupertonicFiles, threads: Int, cpuMask: Long = 0L) {
        requireAvailable()
        check(!handles.isClosed) { NativeHandleGuard.CLOSED_MESSAGE }
        val fresh = nativeCreateSupertonic(files.durationPredictor, files.textEncoder, files.vectorEstimator, files.vocoder, files.config,
            files.unicodeIndexer, files.voiceStyle, threads, cpuMask)
        check(fresh != 0L) { "The voice engine could not load the model" }
        val rate = nativeSampleRate(fresh)
        val count = nativeSpeakers(fresh)
        handles.replace(fresh) { sampleRate = rate; speakers = count }
    }

    /** True when stopped early. The handle stays shared for the whole call, so [close] waits for it after interrupting it. */
    fun synthesize(text: String, language: String, speaker: Int, speed: Float, steps: Int, maxChunkChars: Int, sink: TtsChunkSink): Boolean =
        handles.use { nativeSynthesize(it, text, language, speaker, speed, steps, maxChunkChars, sink) } == 1

    fun cancel() = handles.interruptInFlight()

    @Synchronized fun close() { handles.close(); sampleRate = 0; speakers = 0 }

    companion object {
        @Volatile private var failure: String? = "Voice engine library loader not installed"

        /** Installs the platform loader and loads the library once; a later call after success keeps the first library. */
        @Synchronized fun install(platformLoader: NativeLibraryLoader) {
            if (failure == null) return
            failure = try { platformLoader.load(); null } catch (t: Throwable) { t.message ?: t.javaClass.simpleName }
        }

        val loadError: String? get() = failure
        val available: Boolean get() = failure == null
        fun requireAvailable() { check(available) { "Voice engine library unavailable: $failure" } }
    }
}
