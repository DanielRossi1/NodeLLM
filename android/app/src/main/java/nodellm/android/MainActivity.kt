package nodellm.android

import android.Manifest
import android.app.*
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.Bundle
import android.view.WindowManager
import android.net.Uri
import android.util.Log
import android.view.ViewGroup
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.widget.FrameLayout
import nodellm.core.KeepAwakeGrace
import nodellm.core.VisibleInstances
import nodellm.gateway.BuiltinService

class MainActivity : Activity() {
    private companion object { const val HOME = "https://nodellm.local/"; const val BACK_ANSWER_MS = 400L; const val SCREEN_POLL_MS = 1000L; const val SERVICE_REQUEST_BASE = 40
        /** Started instances of this activity in the process: overlapping instances must not clear the visible flag of the one in front. */
        val instances = VisibleInstances() }
    private val ui = Handler(Looper.getMainLooper())
    private val node get() = (application as NodeApplication).node
    private lateinit var web: WebView
    private lateinit var channel: NativeChannel
    private lateinit var historySaver: HistoryDocumentSaver
    private lateinit var exporter: FileExporter
    private lateinit var camera: CameraCapture
    private lateinit var speech: SpeechPort
    private lateinit var voice: VoicePort
    private val modelRequest = 11
    private val fileRequest = 13
    private var pendingFiles: ValueCallback<Array<Uri>>? = null
    private val crashes = RendererCrashPolicy()

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 12)
        startForegroundService(Intent(this, NodeService::class.java))
        speech = SpeechPort(this, node)
        voice = VoicePort(this, node) { code -> requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), code) }
        web = newWebView()
        historySaver = HistoryDocumentSaver(this,node); exporter = FileExporter(this); camera = CameraCapture.of(this).also { it.restore(state) }
        channel = NativeChannel(node, web, backup = historySaver::save, appearance = { color -> PhoneAppearance.apply(window, web, color) }, exporter = exporter::export, cameraAvailable = camera::available)
        node.modelPicker = picker; node.servicePermissionPrompt = servicePrompt; node.uiListener = updates; node.exitListener = exit
        setContentView(PhoneWindow.host(window, web))
        // Debuggable builds only: an adb start with --ez nodellm.debug.crash_renderer true crashes the renderer once (recovery test).
        val crashTest = (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0 && intent.getBooleanExtra("nodellm.debug.crash_renderer", false)
        web.loadUrl(if (crashTest) "chrome://crash" else HOME)
    }

    private fun newWebView(): WebView = LocalWebSurface.create(this, ::chooseFiles, { view -> channel.attach(); speech.attach(view); voice.attach(view) }, ::rendererGone)

    /** A renderer that died leaves its WebView dead: a fresh WebView replaces it and reloads the page; after a crash loop the error screen is shown. */
    private fun rendererGone(dead: WebView, detail: RenderProcessGoneDetail): Boolean {
        Log.w("NodeLLM", "WebView renderer gone: didCrash=${detail.didCrash()} priorityAtExit=${detail.rendererPriorityAtExit()}")
        if (dead !== web) return true // an earlier callback already replaced this view
        val container = dead.parent as? FrameLayout ?: return true
        container.removeView(dead); dead.destroy()
        val replacement = newWebView().also { web = it; channel.rebind(it) }
        if (crashes.allowReload()) attachPage(container, replacement)
        else container.addView(RendererRecovery.errorScreen(this) { crashes.reset(); container.removeAllViews(); attachPage(container, replacement) },
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        return true
    }

    private fun attachPage(container: FrameLayout, view: WebView) {
        container.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        view.loadUrl(HOME)
    }

    private val picker: () -> Unit = { runOnUiThread { pickModel() } }
    private val servicePrompt: (BuiltinService) -> Unit = { service -> runOnUiThread { askForService(service) } }
    private val updates: () -> Unit = { channel.event("updated") }
    private val exit: () -> Unit = { runOnUiThread { finishAndRemoveTask() } }

    override fun onResume() { super.onResume(); node.foreground = true; EventNotifier.clear(this); screenTick.run() } // the chat now shows them
    override fun onStart() { super.onStart(); node.visible = instances.started() }
    override fun onStop() { node.visible = instances.stopped(); super.onStop() }
    override fun onPause() { node.foreground = false; ui.removeCallbacks(screenTick); window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON); screenOn = false; super.onPause() }

    /** The screen stays on only while a reply streams and for [KeepAwakeGrace.GRACE_MILLIS] after it; the flag is changed only when the decision changes. */
    private val awake = KeepAwakeGrace()
    private var screenOn = false
    private val screenTick: Runnable = object : Runnable {
        override fun run() {
            val keep = awake.keepOn(!node.engine.idle(), SystemClock.elapsedRealtime())
            if (keep != screenOn) {
                screenOn = keep
                if (keep) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
            ui.postDelayed(this, SCREEN_POLL_MS)
        }
    }

    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        super.onActivityResult(request, result, data)
        if (request == historySaver.requestCode) historySaver.result(result,data)
        if (request == exporter.requestCode) exporter.result(result, data)
        if (request == camera.requestCode) camera.result(result)
        if (request == fileRequest) { pendingFiles?.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(result, data)); pendingFiles = null }
        if (request == modelRequest && result == RESULT_OK) data?.data?.let { uri ->
            runCatching { node.control.importModel(uri) }.onFailure { channel.event("updated") }
        }
    }

    /** Back closes the innermost open layer or returns to Chat inside the page (web/back-navigation.js). Only the root Chat page
     *  is left, by moving the task to the background: finishing the activity would destroy the WebView and the user's place.
     *  A dead or busy WebView never answers: after BACK_ANSWER_MS the task is moved to the background instead. Both paths run on the UI thread. */
    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        var answered = false
        val fallback = Runnable { if (!answered) { answered = true; moveTaskToBack(true) } }
        ui.postDelayed(fallback, BACK_ANSWER_MS)
        web.evaluateJavascript("window.nodellmBack ? window.nodellmBack() : false") { handled ->
            if (answered) return@evaluateJavascript
            answered = true; ui.removeCallbacks(fallback)
            if (handled != "true") moveTaskToBack(true)
        }
    }

    override fun onSaveInstanceState(state: Bundle) { super.onSaveInstanceState(state); camera.save(state) }

    /** Attachment picker for the chat page (the camera for an image input with `capture`); a previous unanswered request is closed first. */
    private fun chooseFiles(callback: ValueCallback<Array<Uri>>, params: WebChromeClient.FileChooserParams): Boolean {
        if (params.isCaptureEnabled && params.acceptTypes.any { it.startsWith("image/") }) return camera.start(callback)
        pendingFiles?.onReceiveValue(null); pendingFiles = callback
        return runCatching { startActivityForResult(params.createIntent().addCategory(Intent.CATEGORY_OPENABLE), fileRequest) }
            .onFailure { pendingFiles = null; callback.onReceiveValue(null) }.isSuccess
    }

    private fun pickModel() {
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*")
            .addCategory(Intent.CATEGORY_OPENABLE), modelRequest)
    }

    /** The Android prompt of one service bridge; without a missing permission the switch is simply confirmed. */
    private fun askForService(service: BuiltinService) {
        val missing = node.servicePermissions.missing(service)
        if (missing.isEmpty()) { node.mcp.completeBuiltinServiceRequest(service); node.notifyUi(); return }
        requestPermissions(missing.toTypedArray(), SERVICE_REQUEST_BASE + service.ordinal)
    }

    /** The answer to a service prompt: the switch is ON only if Android granted the permission. Other requests are not ours. */
    override fun onRequestPermissionsResult(request: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(request, permissions, results)
        if (request == camera.permissionRequestCode) camera.permissionResult(results.firstOrNull() == android.content.pm.PackageManager.PERMISSION_GRANTED)
        if (request == VoicePort.PERMISSION_REQUEST) voice.permissionResult(results.firstOrNull() == android.content.pm.PackageManager.PERMISSION_GRANTED)
        if (request < SERVICE_REQUEST_BASE) return
        val service = BuiltinService.entries.getOrNull(request - SERVICE_REQUEST_BASE) ?: return
        node.mcp.completeBuiltinServiceRequest(service)
        node.notifyUi()
    }

    override fun onDestroy() {
        if (::speech.isInitialized) speech.release()
        if (::voice.isInitialized) voice.release()
        // Clear only what THIS instance registered: another MainActivity may be the one on screen now.
        if (node.modelPicker === picker) node.modelPicker = null
        if (node.servicePermissionPrompt === servicePrompt) node.servicePermissionPrompt = null
        if (node.uiListener === updates) node.uiListener = null
        if (node.exitListener === exit) node.exitListener = null
        ui.removeCallbacks(screenTick); pendingFiles?.onReceiveValue(null); pendingFiles = null
        historySaver.close(); exporter.close(); camera.close(); channel.close(); web.destroy(); super.onDestroy()
    }
}
