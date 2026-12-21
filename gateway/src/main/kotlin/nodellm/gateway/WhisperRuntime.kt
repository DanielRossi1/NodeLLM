package nodellm.gateway

/**
 * whisper.cpp through libnodellm-stt (native/stt): the same JNI library serves Android and the desktop host.
 * Loading the library is platform work done behind [NativeLibraryLoader]: the host installs one that calls
 * System.load with an absolute path, Android one that checks the CPU and calls System.loadLibrary("nodellm-stt").
 * Handles are opaque context pointers. CPU only; no accelerator is claimed.
 */
class WhisperRuntime {
    private external fun nativeLoad(path: String, threads: Int): Long
    private external fun nativeFree(handle: Long)
    private external fun nativeCancel(handle: Long)
    /** True when the warm-up ran to the end, false when a cancel stopped it. */
    private external fun nativeWarm(handle: Long, threads: Int): Boolean
    private external fun nativeSystemInfo(): String
    private external fun nativeConfigure(handle: Long, beamSize: Int, vadModelPath: String, vadThreshold: Float, vadMinSpeechMs: Int,
                                         vadMinSilenceMs: Int, vadSpeechPadMs: Int, vadMaxSpeechSeconds: Float,
                                         dynamicAudioCtx: Boolean, audioCtxMargin: Int, audioCtxMin: Int, shortClipMaxSeconds: Float,
                                         shortClipFallback: Boolean, fixedAudioCtx: Int)
    /** Fields: [language, audioMs, processingMs, segmentCount, audioCtx] then per segment [no-speech, text]: String for the ASCII header and the no-speech values, ByteArray (UTF-8, undecoded) for each segment text. */
    private external fun nativeTranscribe(handle: Long, pcm: FloatArray, language: String, translate: Boolean, threads: Int): Array<Any>?

    private val handles = NativeHandleGuard(free = { nativeFree(it) }, interrupt = { nativeCancel(it) })
    @Volatile private var info: SpeechModelInfo? = null

    val loaded: SpeechModelInfo? get() = info

    fun systemInfo(): String { requireAvailable(); return nativeSystemInfo() }

    @Synchronized fun load(modelPath: String, threads: Int, decoding: SpeechDecoding) {
        requireAvailable()
        check(!handles.isClosed) { NativeHandleGuard.CLOSED_MESSAGE }
        require(modelPath.isNotBlank()) { "Speech model path is empty" }
        val fresh = nativeLoad(modelPath, threads)
        try {
            val vad = decoding.vad
            val window = decoding.window
            nativeConfigure(fresh, decoding.beamSize, decoding.vadModelPath.orEmpty(), vad.threshold, vad.minSpeechMs,
                vad.minSilenceMs, vad.speechPadMs, vad.maxSpeechSeconds, window.dynamic, window.marginPositions, window.minPositions,
                window.shortClipMaxSeconds, window.temperatureFallback, window.fixedPositions)
        } catch (failure: Throwable) {
            nativeFree(fresh)
            throw failure
        }
        val name = modelPath.substringAfterLast('/').substringAfterLast('\\')
        val model = SpeechModelInfo(name.substringBeforeLast('.').removePrefix("ggml-"), modelPath, !name.contains(".en"))
        // The guard frees [fresh] itself when a close won the race, and frees the previous handle under the same lock.
        handles.replace(fresh) { info = model }
    }

    /**
     * Null when cancelled. The handle stays shared for the whole native call, so [close] and [load] wait for it; a close
     * interrupts it first. Concurrent calls serialize inside the native layer. Text is decoded here, not filtered.
     */
    fun transcribe(pcm16k: FloatArray, language: String?, translate: Boolean, threads: Int): RawTranscription? {
        val fields = handles.use { nativeTranscribe(it, pcm16k, language.orEmpty(), translate, threads) } ?: return null
        val count = (fields[3] as String).toInt()
        val texts = decodeSegmentTexts(List(count) { fields[6 + 2 * it] as ByteArray })
        val segments = List(count) { i ->
            SpeechSegment(text = texts[i], noSpeechProbability = (fields[5 + 2 * i] as String).toInt() / 1_000_000f)
        }
        return RawTranscription(segments, fields[0] as String, (fields[1] as String).toLong(), (fields[2] as String).toLong(),
            (fields[4] as String).toInt())
    }

    /** Runs the model once on synthetic audio so the first transcription is not the first run; false when cancelled. Output is discarded. */
    fun warm(threads: Int): Boolean = handles.use { nativeWarm(it, threads) }

    fun cancel() = handles.interruptInFlight()

    @Synchronized fun close() {
        handles.close()
        info = null
    }

    companion object {
        @Volatile private var failure: String? = "Speech engine library loader not installed"

        /** Installs the platform loader and loads the library once; a later call after success keeps the first library. */
        @Synchronized fun install(platformLoader: NativeLibraryLoader) {
            if (failure == null) return
            failure = try { platformLoader.load(); null } catch (t: Throwable) { t.message ?: t.javaClass.simpleName }
        }

        val loadError: String? get() = failure
        val available: Boolean get() = failure == null

        fun requireAvailable() { check(available) { "Speech engine library unavailable: $failure" } }
    }
}

/**
 * Decodes whisper segment texts (UTF-8 bytes, in order). Whisper cuts segments at token edges, and a token can hold part of a
 * code point, so an incomplete tail is carried into the next segment instead of being replaced: an emoji or accented letter
 * split across two segments decodes whole. Malformed bytes become U+FFFD (the JDK replacement), and a tail still incomplete at
 * the end of the last segment is decoded that way too. Each output string belongs to the segment that completed it.
 */
fun decodeSegmentTexts(parts: List<ByteArray>): List<String> {
    val out = ArrayList<String>(parts.size)
    var carry = ByteArray(0)
    for (part in parts) {
        val bytes = carry + part
        val complete = completeUtf8Length(bytes)
        out += String(bytes, 0, complete, Charsets.UTF_8)
        carry = bytes.copyOfRange(complete, bytes.size)
    }
    if (carry.isNotEmpty()) out[out.lastIndex] = out[out.lastIndex] + String(carry, Charsets.UTF_8)
    return out
}

/** Length of the prefix of [bytes] that ends on a code point boundary, so only a trailing partial sequence is left out. */
private fun completeUtf8Length(bytes: ByteArray): Int {
    val lead = (bytes.size - 1 downTo maxOf(0, bytes.size - 3)).firstOrNull { (bytes[it].toInt() and 0xC0) != 0x80 } ?: return bytes.size
    val first = bytes[lead].toInt() and 0xFF
    val length = when {
        first < 0x80 -> 1
        first shr 5 == 0b110 -> 2
        first shr 4 == 0b1110 -> 3
        first shr 3 == 0b11110 -> 4
        else -> 1
    }
    return if (lead + length > bytes.size) lead else bytes.size
}

/** Loads libnodellm-stt for the platform; throws with an actionable message when it cannot. */
fun interface NativeLibraryLoader { fun load() }

/** Engine output before the clean-up of [SpeechTextFilter]: segments in order, language and timings. */
/** [audioContext] is the encoder window used, in 20 ms positions (1500 = whisper's full 30 s window). */
data class RawTranscription(val segments: List<SpeechSegment>, val language: String, val durationMs: Long, val processingMs: Long,
                            val audioContext: Int = SpeechEncoderWindow.FULL_POSITIONS)

/**
 * [SpeechToText] over whisper.cpp. [maximumThreads] caps CPU threads whatever the caller asks; [decoding] holds the
 * decoder and VAD settings applied at every [load].
 */
class WhisperSpeechToText(
    private val runtime: WhisperRuntime = WhisperRuntime(),
    val maximumThreads: Int = SpeechThreads.cap(),
    private val decoding: SpeechDecoding = SpeechDecoding(),
) : SpeechToText {
    init { require(maximumThreads >= 1) { "Thread cap must be positive" } }

    override val loaded: SpeechModelInfo? get() = runtime.loaded
    override val threads: Int get() = maximumThreads

    fun load(modelPath: String) = runtime.load(modelPath, maximumThreads, decoding)

    override fun transcribe(pcm: FloatArray, sampleRate: Int, language: String?, translate: Boolean): Transcription {
        require(pcm.isNotEmpty()) { "No audio to transcribe" }
        val code = language?.trim()?.lowercase()?.takeIf { it.isNotEmpty() && it != "auto" }
        require(code == null || SpeechLanguage.accepts(code)) { "Unknown language code" }
        val audio = Pcm.resample(pcm, sampleRate)
        val raw = runtime.transcribe(audio, code, translate, maximumThreads) ?: throw SpeechCancelled()
        return Transcription(SpeechTextFilter.clean(raw.segments), raw.language, raw.durationMs, raw.processingMs)
    }

    override fun warm(): Boolean = runtime.warm(maximumThreads)
    override fun cancel() = runtime.cancel()
    override fun close() = runtime.close()
}
