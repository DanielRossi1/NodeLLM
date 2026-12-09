package nodellm.android

import java.io.File

/** Outcome of loading a projector (mmproj) next to the loaded language model; see native/vision-projector.hpp. */
data class ProjectorLoadReport(
    val loaded: Boolean, val vision: Boolean, val audio: Boolean, val mrope: Boolean, val error: String,
    val projectorType: String, val projectionDim: Long, val fileBytes: Long, val initMs: Long, val rssDeltaBytes: Long,
) {
    /** True only when the projector loaded and reports a vision encoder; says nothing about image generation. */
    val usable: Boolean get() = loaded && vision && error.isEmpty()
}

/**
 * Load probe: initializes the projector against the loaded model and frees it again. No image is encoded and no engine
 * state is kept, so the text model stays usable; the capability flags of the node are not changed by this class.
 */
internal object VisionProjectorProbe {
    private external fun nativeProbe(handle: Long, path: ByteArray): Array<String>?

    /** Runs under the backend monitor (one physical inference slot); a missing model or file is reported, not thrown. */
    fun probe(backend: NativeBackend, projector: File): ProjectorLoadReport = synchronized(backend) {
        val handle = backend.handle
        check(handle != 0L) { "Model unavailable" }
        val values = nativeProbe(handle, projector.absolutePath.toByteArray()) ?: error("Projector probe failed")
        ProjectorLoadReport(values[1] == "1", values[2] == "1", values[3] == "1", values[4] == "1", values[0], values[5],
            values[6].toLong(), values[7].toLong(), values[8].toLong(), values[9].toLong())
    }
}
