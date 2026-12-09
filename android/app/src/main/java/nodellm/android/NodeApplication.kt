package nodellm.android

import android.app.Application

class NodeApplication : Application() {
    // An isolated service must never initialize model storage, keys or the server.
    private val runtime = lazy { NodeRuntime(this) }
    val node: NodeRuntime get() = runtime.value

    /** Android asks the whole process for memory; a process that never built the runtime has nothing to give back. */
    @Deprecated("Deprecated in Java")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (runtime.isInitialized()) runtime.value.trimMemory(level)
    }
}
