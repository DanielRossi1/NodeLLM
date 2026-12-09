package nodellm.android

import android.content.Context
import android.content.SharedPreferences
import com.google.gson.Gson
import java.io.File
import nodellm.core.GpuProbe

/**
 * Opens the OpenCL backend module and reports the GPU, once per process, and only when the master asks about the GPU or selects it.
 * CPU runs never reach this object. The phone's own libOpenCL.so is used (manifest uses-native-library, required=false); a phone
 * without it behaves exactly as before. A marker written before the driver is touched blocks the probe for this installed build
 * if the previous attempt ended the app, so a driver crash cannot repeat at every start.
 */
object GpuBackend {
    init { System.loadLibrary("nodellm") }
    private const val LIBRARY = "libggml-opencl.so"
    private const val MARKER = "gpu-probe-running"
    @Volatile private var cached: GpuProbe? = null

    @Synchronized fun probe(context: Context, preferences: SharedPreferences): GpuProbe {
        cached?.let { return it }
        val build = context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime.toString()
        val probe = if (preferences.getString(MARKER, null) == build) GpuProbe(false, reason = "The previous GPU probe ended the app, so the GPU stays off for this installed build.")
        else try {
            check(preferences.edit().putString(MARKER, build).commit()) { "Could not record the GPU probe." }
            val cache = File(context.cacheDir, "opencl-kernels").also { it.mkdirs() }.absolutePath
            @Suppress("UNCHECKED_CAST") val report = Gson().fromJson(nativeLoad(LIBRARY, cache), Map::class.java) as Map<String, Any?>
            preferences.edit().remove(MARKER).commit()
            GpuProbe(report["available"] == true, report["device"] as? String ?: "", report["driver"] as? String ?: "",
                (report["memoryBytes"] as? Number)?.toLong() ?: 0L, report["reason"] as? String)
        } catch (error: Exception) {
            preferences.edit().remove(MARKER).commit()
            GpuProbe(false, reason = error.message ?: "The GPU backend could not be probed.")
        }
        cached = probe
        return probe
    }

    private external fun nativeLoad(library: String, cacheDir: String): String
}

/** JNI entry of the on-device CPU versus GPU check (native/gpu-selftest.cpp). */
object GpuSelfTestNative {
    init { System.loadLibrary("nodellm") }
    external fun nativeRun(path: ByteArray, threads: Int, promptTokens: Int, decodeTokens: Int): String
}
