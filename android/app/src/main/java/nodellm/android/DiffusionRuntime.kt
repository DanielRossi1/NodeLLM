package nodellm.android

/** Sampling progress sink implemented in Kotlin, called from the native generation thread. */
fun interface DiffusionProgress {
    fun onProgress(completed: Int, total: Int)
}

/**
 * JNI calls for stable-diffusion.cpp (native/diffusion-jni.cpp in libnodellm-sd.so).
 * Handles are opaque context pointers; generate returns interleaved RGB bytes (3 per pixel, row-major).
 */
object DiffusionRuntime {
    /** libnodellm-sd is built for API 28+ (its posix_spawn use) and ARMv8.2 dotprod; older devices simply have no image engine. */
    private fun cpuHasDotprod(): Boolean = try { java.io.File("/proc/cpuinfo").readText().contains("asimddp") } catch (_: Exception) { false }

    val loadError: String? = try {
        check(cpuHasDotprod()) { "This device CPU lacks ARM dotprod instructions." }
        System.loadLibrary("nodellm-sd"); null
    } catch (t: Throwable) {
        android.util.Log.w("NodeLLM", "libnodellm-sd unavailable: ${t.javaClass.simpleName}: ${t.message}")
        t.message
    }
    val available: Boolean get() = loadError == null

    fun requireAvailable() { check(available) { "Image engine library failed to load: $loadError" } }

    external fun nativeLoad(path: String, threads: Int, backend: String): Long
    external fun nativeFree(handle: Long)
    external fun nativeSupportsImage(handle: Long): Boolean
    external fun nativeVersionName(handle: Long): String
    external fun nativeDevices(): String
    external fun nativeCancel(handle: Long)
    external fun nativeGenerate(
        handle: Long, prompt: String, negative: String, width: Int, height: Int, steps: Int,
        cfg: Double, seed: Long, sampler: String, scheduler: String, callback: DiffusionProgress?,
    ): ByteArray?
}
