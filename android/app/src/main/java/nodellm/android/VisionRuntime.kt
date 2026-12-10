package nodellm.android

import nodellm.core.ImageInput
import java.io.File

/**
 * The projector attached to the model loaded in [backend] (native/vision-context.hpp). It lives and dies with that engine:
 * a new load or a close drops it natively and [forget] drops this record. All calls run under the backend monitor, the one
 * physical inference slot, so the encoder is never used by two requests and is never freed while one runs.
 * Whether the node offers image input is decided elsewhere; this class only reports what the loaded pair really did.
 */
internal class VisionRuntime(private val backend: NativeBackend) {
    /** Result of the last [attach]; null while no attach was tried for this engine. */
    @Volatile var attached: ProjectorLoadReport? = null; private set
    val ready: Boolean get() = attached?.usable == true && backend.handle != 0L
    private val tokenCounts = HashMap<String, Int>()

    private external fun nativeAttach(handle: Long, path: ByteArray, maxImageTokens: Int): Array<String>?
    private external fun nativeDetach(handle: Long): Boolean
    private external fun nativeConfigureReuse(handle: Long, embeddingBytes: Long, reuseKv: Boolean): Boolean
    private external fun nativeImageTokens(handle: Long, png: ByteArray): Int

    /** A refused projector is reported, never thrown: the text model stays loaded and usable. */
    fun attach(projector: File, maxImageTokens: Int = DEFAULT_IMAGE_TOKENS): ProjectorLoadReport = synchronized(backend) {
        check(backend.handle != 0L) { "Model unavailable" }
        require(maxImageTokens in 16..4096) { "Image token cap outside 16..4096" }
        tokenCounts.clear()
        val values = nativeAttach(backend.handle, projector.absolutePath.toByteArray(), maxImageTokens) ?: error("Projector attach failed")
        ProjectorLoadReport(values[1] == "1", values[2] == "1", values[3] == "1", values[4] == "1", values[0], values[5],
            values[6].toLong(), values[7].toLong(), values[8].toLong(), values[9].toLong()).also { attached = it }
    }

    /**
     * Work kept between the steps of one image chat: the projector output of recent images (at most [embeddingBytes], 0 = none) and,
     * with [reuseKv], the KV cells of the previous step for the same owner. Both are on by default (32 MiB, KV reuse), RAM only, and go with the projector.
     * Reuse never changes the output; this exists so a test can compare it with a full re-prefill.
     */
    fun configureReuse(embeddingBytes: Long, reuseKv: Boolean): Boolean = synchronized(backend) {
        backend.handle != 0L && nativeConfigureReuse(backend.handle, embeddingBytes, reuseKv)
    }

    fun detach() = synchronized(backend) {
        if (backend.handle != 0L) nativeDetach(backend.handle)
        forget()
    }

    /** The engine went away: its projector went with it. */
    fun forget() { attached = null; tokenCounts.clear() }

    /** Prompt tokens of [images] (projector begin and end tokens included), counted without encoding; cached per image id. */
    fun imageTokens(images: List<ImageInput>): Int = images.sumOf { image ->
        if (images.isNotEmpty()) check(ready) { "No vision projector is attached to the loaded model." }
        synchronized(tokenCounts) { tokenCounts[image.id] } ?: nativeImageTokens(backend.handle, image.png()).also { count ->
            check(count > 0) { "The image could not be measured." }
            synchronized(tokenCounts) { tokenCounts[image.id] = count }
        }
    }

    companion object { const val DEFAULT_IMAGE_TOKENS = nodellm.core.ProjectorMemory.DEFAULT_IMAGE_TOKENS }
}
