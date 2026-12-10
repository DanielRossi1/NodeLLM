package nodellm.android

import android.app.Service
import android.content.pm.ApplicationInfo
import android.content.Intent
import android.os.*
import android.util.Log
import java.io.File
import java.util.concurrent.Executors
import nodellm.gateway.SandboxFrameLog

object SandboxNative {
    init { System.loadLibrary("nodellm_sandbox") }
    /** [modules] is the project frame of a path run (empty otherwise): see native/sandbox-modules.h. */
    external fun run(source: ByteArray, modules: ByteArray): String
}

/** No host modules, JNI handles, file descriptors, secrets or network permissions enter JS. */
class SandboxService : Service() {
    private companion object { const val TAG = "NodeLLM" }
    private val worker = Executors.newSingleThreadExecutor()
    private val messenger = Messenger(Handler(Looper.getMainLooper()) { message ->
        val source = message.data.getString("source") ?: ""
        val language = message.data.getString("language") ?: ""
        val modules = message.data.getString("modules") ?: ""
        val reply = message.replyTo
        worker.execute {
            if ((applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0) Log.d(TAG, SandboxFrameLog.describe(language, modules))
            val result = try {
                SandboxRuntimes.run(language, source.toByteArray(Charsets.UTF_8), modules.toByteArray(Charsets.UTF_8))
            }
                catch (_: Throwable) { "ERROR\nSandbox runtime unavailable" }
            val data = Bundle().apply {
                putString("result", result); putInt("uid", Process.myUid())
                putBoolean("privateDataDenied", !File(applicationInfo.dataDir, "files").canRead())
                putBoolean("networkPermissionDenied", checkSelfPermission("android.permission.INTERNET") != android.content.pm.PackageManager.PERMISSION_GRANTED)
            }
            runCatching { reply.send(Message.obtain().apply { this.data = data }) }
        }
        true
    })
    override fun onCreate() {
        super.onCreate()
        // A registry/adapter drift must be visible, but never stops the node: unknown ids already answer with a protocol error.
        SandboxRuntimes.registryMismatch()?.let { Log.e(TAG, it) }
    }
    override fun onBind(intent: Intent): IBinder = messenger.binder
    override fun onDestroy() { worker.shutdownNow(); super.onDestroy(); Process.killProcess(Process.myPid()) }
}
