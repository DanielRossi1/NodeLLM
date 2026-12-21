package nodellm.android

import nodellm.gateway.WhisperRuntime

/**
 * Platform loader of libnodellm-stt (whisper.cpp, docs/speech.md). The library is built for ARMv8.2 dotprod like the image
 * engine, so a CPU without it reports speech-to-text as unavailable instead of crashing on an illegal instruction.
 */
object AndroidSpeechLibrary {
    private fun cpuHasDotprod(): Boolean = try { java.io.File("/proc/cpuinfo").readText().contains("asimddp") } catch (_: Exception) { false }

    /** Idempotent; the load error (null when loaded) is on [WhisperRuntime.loadError]. */
    fun install() = WhisperRuntime.install {
        check(cpuHasDotprod()) { "This device CPU lacks ARM dotprod instructions." }
        System.loadLibrary("nodellm-stt")
    }

    /** Load error after [install]; null when the library is ready. */
    fun error(): String? { install(); return WhisperRuntime.loadError }
}
