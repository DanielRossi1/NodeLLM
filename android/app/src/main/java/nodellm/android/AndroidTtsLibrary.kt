package nodellm.android

import nodellm.gateway.SherpaRuntime

/**
 * Platform loader of libnodellm-speech (sherpa-onnx and ONNX Runtime, docs/tts-plan.md). The library bundles its own C++ runtime and
 * ONNX Runtime, binds its symbols locally and needs no CPU feature beyond base ARMv8 (ONNX Runtime selects its kernels at run time).
 */
object AndroidTtsLibrary {
    /** Idempotent; the load error (null when loaded) is on [SherpaRuntime.loadError]. */
    fun install() = SherpaRuntime.install { System.loadLibrary("nodellm-speech") }

    /** Load error after [install]; null when the library is ready. */
    fun error(): String? { install(); return SherpaRuntime.loadError }
}
