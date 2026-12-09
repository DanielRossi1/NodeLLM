package nodellm.android

import nodellm.core.TrimLevel

/**
 * JNI calls for runtime signals (native/runtime-signals-jni.cpp). All are safe from any thread; [trim] and [workerTids]
 * must follow the backend lock rules documented on their NativeBackend callers.
 */
object NativeRuntimeJni {
    /** Publishes [nodellm.core.ThermalBand.level] to the decode loop's atomic (native/thermal-band.hpp). */
    external fun nativeSetThermalBand(level: Int)
    private external fun nativeTrim(handle: Long, level: Int): Boolean
    /** Kernel thread ids of the native compute workers; empty until the persistent pool exists. */
    external fun nativeWorkerTids(handle: Long): IntArray

    fun trim(handle: Long, level: TrimLevel): Boolean = nativeTrim(handle, level.code)
}
