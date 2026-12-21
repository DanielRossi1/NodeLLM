package nodellm.android

import android.content.*
import android.content.pm.ApplicationInfo
import android.os.*
import android.util.Log
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import nodellm.gateway.*

/** Runs code in the isolated :sandbox process. The language registry supplies the limits; the native result is parsed by SandboxResult. */
class SandboxClient(private val context: Context) {
    private companion object { const val TAG = "NodeLLM"; val slot = SandboxSlot() }
    fun run(source: String, language: String = "javascript", cancelled: () -> Boolean = { false }, modules: String = ""): ToolExecution {
        val spec = SandboxLanguages.find(language)
        check(spec != null && SandboxLanguages.isAvailable(spec.id)) { "Sandbox language unavailable: ${language.take(32)}" }
        // One run per sandbox process: a runaway run is stopped at its own timeout and cannot delay the next one (see SandboxSlot).
        check(slot.acquire(cancelled)) { "Execution cancelled" }
        try { return runBound(source, spec, cancelled, modules) } finally { slot.release() }
    }

    private fun runBound(source: String, spec: SandboxLanguage, cancelled: () -> Boolean, modules: String): ToolExecution {
        val ready = CountDownLatch(1)
        var response: Bundle? = null
        var failed = false
        val replies = Messenger(Handler(Looper.getMainLooper()) { message ->
            response = message.data; ready.countDown(); true
        })
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, service: IBinder) {
                runCatching { Messenger(service).send(Message.obtain().apply {
                    data = Bundle().apply { putString("source", source); putString("language", spec.id); putString("modules", modules) }; replyTo = replies
                }) }.onFailure { failed = true; ready.countDown() }
            }
            override fun onServiceDisconnected(name: ComponentName) { failed = true; ready.countDown() }
            override fun onBindingDied(name: ComponentName) { failed = true; ready.countDown() }
        }
        check(context.bindService(Intent(context, SandboxService::class.java), connection, Context.BIND_AUTO_CREATE)) { "Could not start the sandbox" }
        try {
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(spec.limits.externalTimeoutMs)
            while (!ready.await(50, TimeUnit.MILLISECONDS)) {
                check(!cancelled()) { "Execution cancelled" }
                // The phone stops the run at its external limit: the result is reported as timed out, not as a crash.
                if (System.nanoTime() >= deadline) return SandboxResult.timeout().also { logResult(spec.id, it) }.toExecution(spec)
            }
            check(!failed) { "Sandbox process terminated" }
            val data = checkNotNull(response)
            check(data.getInt("uid") != Process.myUid() && data.getBoolean("privateDataDenied") && data.getBoolean("networkPermissionDenied")) { "Sandbox isolation could not be verified" }
            val parsed = SandboxResult.parse(data.getString("result") ?: error("Empty sandbox response"), spec.limits)
            // Logged before the unbind below: the isolated process is stopped right after it, which is the normal end of a run.
            logResult(spec.id, parsed)
            val result = parsed.toExecution(spec)
            return result.copy(metadata = result.metadata + mapOf("isolatedUid" to true, "privateDataDenied" to true, "networkPermissionDenied" to true))
        } finally { context.unbindService(connection) }
    }

    private fun logResult(language: String, result: SandboxResult) {
        if ((context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0) Log.d(TAG, SandboxResultLog.describe(language, result))
    }
}
