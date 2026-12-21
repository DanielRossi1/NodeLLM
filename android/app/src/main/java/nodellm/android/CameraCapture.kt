package nodellm.android

import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Log
import android.webkit.ValueCallback
import java.io.File

/** What the capture needs from its screen: a context and the activity-result launch (replaced by a fake in tests). */
internal interface CameraHost {
    val context: Context
    fun launch(intent: Intent, requestCode: Int)
    /** The app declares CAMERA, and Android then refuses the capture intent until it is granted. */
    val cameraGranted: Boolean get() = true
    fun requestCamera(requestCode: Int) = Unit
}

/**
 * Takes one photo with the phone's camera app through MediaStore.ACTION_IMAGE_CAPTURE: the camera app does the capture and
 * writes to a private file granted for this one intent ([CaptureFileProvider]). The manifest declares CAMERA for the built-in
 * camera tool, and Android refuses the capture intent of an app that declares it without holding it, so [start] asks first.
 * The page asks through its file input (`capture`), so the LAN browser and the app share one upload path; this class answers
 * that chooser. A result that outlives its page (activity recreated) has nobody to receive it and is discarded.
 */
internal class CameraCapture(private val host: CameraHost, private val uploadGraceMs: Long = UPLOAD_GRACE_MS) {
    val requestCode = 16
    val permissionRequestCode = 17
    private var awaitingPermission: ValueCallback<Array<Uri>>? = null
    private val folder = CaptureFileProvider.folder(host.context)
    private var pending: File? = null
    private var callback: ValueCallback<Array<Uri>>? = null
    private val handler = Handler(Looper.getMainLooper())

    private fun intent() = Intent(MediaStore.ACTION_IMAGE_CAPTURE)

    /** True when a camera app can handle the capture intent; the page hides its camera button otherwise. */
    fun available(): Boolean = intent().resolveActivity(host.context.packageManager) != null

    /** Opens the camera for the chooser [answer]; always answers it (null on any failure) and returns whether the request was taken. */
    fun start(answer: ValueCallback<Array<Uri>>): Boolean {
        callback?.onReceiveValue(null); callback = null; folder.discard(pending); pending = null
        if (!available()) { answer.onReceiveValue(null); return true }
        if (!host.cameraGranted) { awaitingPermission?.onReceiveValue(null); awaitingPermission = answer; host.requestCamera(permissionRequestCode); return true }
        val file = runCatching { folder.create() }.getOrElse { answer.onReceiveValue(null); return true }
        val uri = CaptureFileProvider.uri(file)
        val request = intent().putExtra(MediaStore.EXTRA_OUTPUT, uri).addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            .apply { clipData = ClipData.newRawUri("photo", uri) }
        pending = file; callback = answer
        runCatching { host.launch(request, requestCode) }.onFailure {
            Log.w("NodeLLM", "camera start failed: ${it.javaClass.simpleName}"); finish(file, false)
        }
        return true
    }

    /** The answer to the CAMERA prompt: the waiting chooser opens the camera app when granted, otherwise it is answered with nothing. */
    fun permissionResult(granted: Boolean) {
        val answer = awaitingPermission ?: return; awaitingPermission = null
        if (granted) start(answer) else answer.onReceiveValue(null)
    }

    /** The camera's result: the chooser receives the photo only when the camera left bytes in our file; cancel and failure delete it. */
    fun result(resultCode: Int) {
        val file = pending; pending = null
        if (file == null) return
        finish(file, resultCode == Activity.RESULT_OK && folder.written(file))
    }

    private fun finish(file: File, taken: Boolean) {
        val answer = callback; callback = null; pending = null
        if (taken && answer != null) { answer.onReceiveValue(arrayOf(CaptureFileProvider.uri(file))); handler.postDelayed({ folder.discard(file) }, uploadGraceMs) }
        else { folder.discard(file); answer?.onReceiveValue(null) }
    }

    /** Process or activity recreation while the camera is open: the file name survives, the page that asked does not. */
    fun save(state: Bundle) { pending?.let { state.putString(KEY, it.name) } }
    fun restore(state: Bundle?) { folder.purge(); pending = folder.resolve(state?.getString(KEY)) }

    /** The page is going away: its chooser gets a null answer; the camera's file is deleted when its result arrives, or by age. */
    fun close() { callback?.onReceiveValue(null); callback = null; awaitingPermission?.onReceiveValue(null); awaitingPermission = null }

    companion object {
        private const val KEY = "nodellm.capture"
        /** The page copies the photo into its own attachment store within seconds; the private temp copy is then deleted. */
        const val UPLOAD_GRACE_MS = 120_000L
        fun of(activity: Activity) = CameraCapture(object : CameraHost {
            override val context: Context get() = activity
            override fun launch(intent: Intent, requestCode: Int) = activity.startActivityForResult(intent, requestCode)
            override val cameraGranted: Boolean get() = activity.checkSelfPermission(android.Manifest.permission.CAMERA) == android.content.pm.PackageManager.PERMISSION_GRANTED
            override fun requestCamera(requestCode: Int) = activity.requestPermissions(arrayOf(android.Manifest.permission.CAMERA), requestCode)
        })
    }
}
