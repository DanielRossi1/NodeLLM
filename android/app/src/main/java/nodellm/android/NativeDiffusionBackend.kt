package nodellm.android

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import nodellm.gateway.ImageBackend
import nodellm.gateway.ImageGenerationRequest
import nodellm.gateway.ImageModelInfo
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * stable-diffusion.cpp behind the gateway ImageBackend. One loaded context at a time; generation is
 * synchronous on the image worker and cancellable through the native cancel flag. The native handle is owned by
 * [NativeHandleLease], so a model switch never frees a context that a generation is still using.
 * The GPU is used only after a same-seed CPU/GPU agreement probe on the actual model (see [DiffusionGpuProbe]).
 */
class NativeDiffusionBackend(private val context: Context) : ImageBackend {
    private val lease = NativeHandleLease(cancelNative = { DiffusionRuntime.nativeCancel(it) }, freeNative = { DiffusionRuntime.nativeFree(it) })
    @Volatile private var info: ImageModelInfo? = null
    override val loaded: ImageModelInfo? get() = info

    @Synchronized
    fun load(file: File, id: String, name: String, family: String, threads: Int) {
        closeLocked()
        val handle = chooseContext(file, threads)
        lease.open(handle)
        info = ImageModelInfo(id, name, family)
    }

    private fun chooseContext(file: File, threads: Int): Long {
        val device = openClDevice()
        val gpuWanted = device != null && NodePreferences.diffusionDevice(preferences()) == "gpu"
        if (device == null || !gpuWanted) return loadInternal(file, threads, DiffusionGpuProbe.CPU)
        return when (DiffusionSelfTest.cached(context, device)) {
            true -> runCatching { loadInternal(file, threads, device) }.getOrNull() ?: loadInternal(file, threads, DiffusionGpuProbe.CPU)
            false -> loadInternal(file, threads, DiffusionGpuProbe.CPU)
            null -> probe(file, threads, device)
        }
    }

    private fun probe(file: File, threads: Int, device: String): Long = DiffusionGpuProbe(
        load = { backend -> loadInternal(file, threads, backend) },
        free = { DiffusionRuntime.nativeFree(it) },
        trial = { handle -> tinyImage(handle) },
        writeVerdict = { name, approved -> DiffusionSelfTest.store(context, name, approved) },
        clearVerdict = { name -> DiffusionSelfTest.clear(context, name) },
    ).select(device)

    private fun preferences() = context.getSharedPreferences("node-config", Context.MODE_PRIVATE)

    private fun loadInternal(file: File, threads: Int, backend: String): Long {
        DiffusionRuntime.requireAvailable()
        return DiffusionRuntime.nativeLoad(file.absolutePath, threads, backend)
    }

    private fun openClDevice(): String? = if (!DiffusionRuntime.available) null else runCatching {
        DiffusionRuntime.nativeDevices().lineSequence().map { it.substringBefore('\t').trim() }
            .firstOrNull { it.startsWith("OpenCL", ignoreCase = true) }
    }.getOrNull()

    private fun tinyImage(handle: Long): ByteArray =
        DiffusionRuntime.nativeGenerate(handle, "a cat", "", 64, 64, 1, 7.0, 42, "euler", "auto", null) ?: error("no image")

    override fun generate(request: ImageGenerationRequest, cancelled: () -> Boolean, onProgress: (Int, Int) -> Unit): ByteArray {
        val rgb = lease.use { handle ->
            DiffusionRuntime.nativeGenerate(
                handle, request.prompt, request.negativePrompt, request.width, request.height, request.steps,
                request.cfgScale, request.seed, request.sampler, request.scheduler,
                DiffusionProgress { done, total -> if (!cancelled() && total > 0) onProgress(done, total) },
            )
        } ?: throw IllegalStateException("Image generation was cancelled.")
        check(rgb.size == request.width * request.height * 3) { "The image engine returned an unexpected image." }
        return encodePng(rgb, request.width, request.height)
    }

    override fun cancel() = lease.cancel()

    @Synchronized
    fun close() = closeLocked()

    private fun closeLocked() {
        lease.retire()
        info = null
    }

    private fun encodePng(rgb: ByteArray, width: Int, height: Int): ByteArray {
        val pixels = IntArray(width * height)
        var src = 0
        for (i in pixels.indices) {
            pixels[i] = Color.rgb(rgb[src].toInt() and 0xFF, rgb[src + 1].toInt() and 0xFF, rgb[src + 2].toInt() and 0xFF)
            src += 3
        }
        val bitmap = Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
        try {
            val out = ByteArrayOutputStream()
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) { "Could not encode the generated image." }
            return out.toByteArray()
        } finally {
            bitmap.recycle()
        }
    }
}

/** Cached GPU verdict per device name; a cached refusal falls back to CPU without re-probing. */
object DiffusionSelfTest {
    private const val PREFS = "node-config"

    fun cached(context: Context, device: String): Boolean? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return if (prefs.getString("diffusion-gpu-device", null) == device && prefs.contains("diffusion-gpu-ok")) prefs.getBoolean("diffusion-gpu-ok", false) else null
    }

    fun store(context: Context, device: String, approved: Boolean) {
        check(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("diffusion-gpu-device", device).putBoolean("diffusion-gpu-ok", approved).commit()) { "Could not save the GPU verdict." }
    }

    /** Forgets the verdict for [device] so the next load probes again. */
    fun clear(context: Context, device: String) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getString("diffusion-gpu-device", null) == device) {
            prefs.edit().remove("diffusion-gpu-device").remove("diffusion-gpu-ok").commit()
        }
    }
}
