package nodellm.android

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import nodellm.gateway.ImageBackend
import nodellm.gateway.ImageGenerationRequest
import nodellm.gateway.ImageModelInfo
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.abs

/**
 * stable-diffusion.cpp behind the gateway ImageBackend. One loaded context at a time; generation is
 * synchronous on the engine worker and cancellable through the native cancel flag.
 * The GPU is used only after a same-seed CPU/GPU agreement probe on the actual model (see [probeGpu]).
 */
class NativeDiffusionBackend(private val context: Context) : ImageBackend {
    @Volatile private var handle: Long = 0
    @Volatile private var info: ImageModelInfo? = null
    override val loaded: ImageModelInfo? get() = info

    @Synchronized
    fun load(file: File, id: String, name: String, family: String, threads: Int) {
        closeLocked()
        val gpuName = openClDevice()
        val ctx = when {
            gpuName == null || NodePreferences.diffusionDevice(context.getSharedPreferences("node-config", Context.MODE_PRIVATE)) != "gpu" -> loadInternal(file, threads, "cpu")
            DiffusionSelfTest.cached(context, gpuName) == true -> runCatching { loadInternal(file, threads, gpuName) }.getOrNull() ?: loadInternal(file, threads, "cpu")
            DiffusionSelfTest.cached(context, gpuName) == false -> loadInternal(file, threads, "cpu")
            else -> probeGpu(file, threads, gpuName)
        }
        check(ctx != 0L) { "The image engine could not load this model." }
        handle = ctx
        info = ImageModelInfo(id, name, family)
    }

    private fun loadInternal(file: File, threads: Int, backend: String): Long {
        DiffusionRuntime.requireAvailable()
        return DiffusionRuntime.nativeLoad(file.absolutePath, threads, backend)
    }

    private fun openClDevice(): String? = if (!DiffusionRuntime.available) null else runCatching {
        DiffusionRuntime.nativeDevices().lineSequence().map { it.substringBefore('\t').trim() }
            .firstOrNull { it.startsWith("OpenCL", ignoreCase = true) }
    }.getOrNull()

    /** Loads both backends, keeps the winner's context, caches the decision for this device.
     *  The refusal is persisted before the probe: a native abort during the GPU tiny generation
     *  then leaves the CPU selected instead of crash-looping on every launch. */
    private fun probeGpu(file: File, threads: Int, gpuName: String): Long {
        DiffusionSelfTest.store(context, gpuName, false)
        val cpu = loadInternal(file, threads, "cpu")
        val gpu = runCatching { loadInternal(file, threads, gpuName) }.getOrNull()
        if (gpu == null) {
            DiffusionSelfTest.store(context, gpuName, false)
            return cpu
        }
        val (cpuImage, cpuNanos) = tiny(cpu)
        val gpuResult = runCatching { tiny(gpu) }.getOrNull()
        val gpuImage = gpuResult?.first
        val gpuNanos = gpuResult?.second ?: Long.MAX_VALUE
        val meanDiff = if (gpuImage == null) Int.MAX_VALUE else meanAbsDiff(cpuImage, gpuImage)
        val approved = meanDiff <= 16 && gpuNanos < cpuNanos
        DiffusionSelfTest.store(context, gpuName, approved)
        return if (approved) {
            DiffusionRuntime.nativeFree(cpu); gpu
        } else {
            DiffusionRuntime.nativeFree(gpu); cpu
        }
    }

    private fun tiny(ctx: Long): Pair<ByteArray, Long> {
        val start = System.nanoTime()
        val rgb = DiffusionRuntime.nativeGenerate(ctx, "a cat", "", 64, 64, 1, 7.0, 42, "euler", "auto", null) ?: error("no image")
        return rgb to (System.nanoTime() - start)
    }

    private fun meanAbsDiff(a: ByteArray, b: ByteArray): Int {
        val n = minOf(a.size, b.size)
        if (n == 0) return Int.MAX_VALUE
        var sum = 0L
        for (i in 0 until n) sum += abs((a[i].toInt() and 0xFF) - (b[i].toInt() and 0xFF))
        return (sum / n).toInt()
    }

    override fun generate(request: ImageGenerationRequest, cancelled: () -> Boolean, onProgress: (Int, Int) -> Unit): ByteArray {
        val ctx = handle
        check(ctx != 0L) { "No image model is loaded." }
        val rgb = DiffusionRuntime.nativeGenerate(
            ctx, request.prompt, request.negativePrompt, request.width, request.height, request.steps,
            request.cfgScale, request.seed, request.sampler, request.scheduler,
            DiffusionProgress { done, total -> if (!cancelled() && total > 0) onProgress(done, total) },
        ) ?: throw IllegalStateException("Image generation was cancelled.")
        check(rgb.size == request.width * request.height * 3) { "The image engine returned an unexpected image." }
        return encodePng(rgb, request.width, request.height)
    }

    override fun cancel() {
        handle.takeIf { it != 0L }?.let { DiffusionRuntime.nativeCancel(it) }
    }

    @Synchronized
    fun close() = closeLocked()

    private fun closeLocked() {
        handle.takeIf { it != 0L }?.let { DiffusionRuntime.nativeFree(it) }
        handle = 0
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
        val out = ByteArrayOutputStream()
        check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) { "Could not encode the generated image." }
        bitmap.recycle()
        return out.toByteArray()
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
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("diffusion-gpu-device", device).putBoolean("diffusion-gpu-ok", approved).commit()
    }
}
