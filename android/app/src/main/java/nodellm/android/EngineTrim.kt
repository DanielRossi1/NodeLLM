package nodellm.android

import android.util.Log
import nodellm.core.TrimPolicy
import java.util.concurrent.Executors

/**
 * Turns Android memory-trim callbacks into engine trims. The callback arrives on the main thread, so the work runs on its own
 * background thread: [NativeBackend.trim] waits for any running generation (the backend monitor) and then gives memory back.
 * The level comes from [TrimPolicy]; the engine is released (HARD) only when no request is queued or running.
 */
class EngineTrim(private val backend: NativeBackend, private val idle: () -> Boolean) {
    private val worker = Executors.newSingleThreadExecutor(BackgroundThreads.factory("nodellm-trim"))

    fun onTrimMemory(androidLevel: Int) {
        val level = TrimPolicy.levelFor(androidLevel, idle())
        if (level == null) { Log.i("NodeLLM", "Memory trim skipped (Android level $androidLevel): nothing to release"); return }
        worker.execute {
            // A request may have arrived while this trim waited for the monitor: a HARD trim then steps down to SOFT.
            val applied = if (level == nodellm.core.TrimLevel.HARD && !idle()) nodellm.core.TrimLevel.SOFT else level
            runCatching { backend.trim(applied) }
                .onSuccess { Log.i("NodeLLM", "Memory trim $applied (Android level $androidLevel): applied=$it") }
                .onFailure { Log.w("NodeLLM", "Memory trim failed: ${it.message}") }
        }
    }
}
