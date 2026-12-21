package nodellm.android

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.webkit.ValueCallback

/** Test task "camera": the capture flow with a fake camera app, the provider's limits, the manifest and the real intent. Touches no node data. */
object CameraTask {
    private class FakeCamera(override val context: Context) : CameraHost {
        var request: Intent? = null
        var photo: ByteArray? = null // what the "camera app" writes through the granted URI
        override fun launch(intent: Intent, requestCode: Int) {
            request = intent
            val uri = intent.getParcelableExtra<Uri>(MediaStore.EXTRA_OUTPUT)!!
            photo?.let { bytes -> context.contentResolver.openOutputStream(uri, "w")!!.use { it.write(bytes) } }
        }
    }
    private class Answer : ValueCallback<Array<Uri>> { var answered = false; var uris: Array<Uri>? = null
        override fun onReceiveValue(value: Array<Uri>?) { answered = true; uris = value } }

    fun run(instrumentation: Instrumentation): Map<String, Any?> {
        val context = instrumentation.targetContext; val report = linkedMapOf<String, Any?>()
        val permissions = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS).requestedPermissions.orEmpty()
        // CAMERA is declared for the built-in camera tool only; the attachment button still uses the system camera app.
        check("android.permission.CAMERA" in permissions) { "The app must declare the CAMERA permission for the built-in camera tool" }
        report["cameraPermissionDeclared"] = true
        val cameraGranted = context.checkSelfPermission(android.Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        report["cameraPermissionGranted"] = cameraGranted
        val resolved = Intent(MediaStore.ACTION_IMAGE_CAPTURE).resolveActivity(context.packageManager)
        report["captureIntentResolves"] = resolved != null; report["captureHandler"] = resolved?.packageName
        val host = FakeCamera(context); val capture = CameraCapture(host, uploadGraceMs = 400)
        report["availableMatchesResolution"] = (capture.available() == (resolved != null)).also { check(it) }
        val folder = CaptureFileProvider.folder(context)
        // A photo: the camera writes through EXTRA_OUTPUT; the page's chooser receives that URI and can read the bytes.
        host.photo = ByteArray(5000) { (it % 251).toByte() }; val answer = Answer()
        if (resolved != null) {
            check(capture.start(answer)); val output = host.request!!.getParcelableExtra<Uri>(MediaStore.EXTRA_OUTPUT)!!
            check(output.authority == CaptureFileProvider.AUTHORITY && host.request!!.action == MediaStore.ACTION_IMAGE_CAPTURE)
            check(host.request!!.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION != 0 && host.request!!.clipData?.getItemAt(0)?.uri == output)
            capture.result(Activity.RESULT_OK)
            check(answer.uris?.single() == output) { "The chooser receives the photo" }
            check(context.contentResolver.openInputStream(output)!!.use { it.readBytes() }.contentEquals(host.photo))
            context.contentResolver.query(output, null, null, null, null)!!.use { c -> c.moveToFirst()
                check(c.getString(c.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)) == CaptureFileProvider.DISPLAY_NAME && c.getLong(c.getColumnIndexOrThrow(OpenableColumns.SIZE)) == 5000L) }
            check(context.contentResolver.getType(output) == "image/jpeg")
            for (bad in listOf("../x.jpg", "x.jpg", "12345678-1234-1234-1234-123456789abc.jpg")) check(runCatching {
                context.contentResolver.openInputStream(Uri.Builder().scheme("content").authority(CaptureFileProvider.AUTHORITY).appendPath(bad).build())!!.close() }.isFailure) { "Foreign name $bad" }
            Thread.sleep(1500); instrumentation.waitForIdleSync()
            check(runCatching { context.contentResolver.openInputStream(output)!!.close() }.isFailure) { "The temp photo is deleted after the grace period" }
            report["tempPhotoDeletedAfterUpload"] = true
            report["photoDeliveredAndReadable"] = true; report["foreignNamesRefused"] = true
            // Cancel and an empty file: the chooser gets null and the temp file is removed at once.
            for ((name, bytes, code) in listOf(Triple("cancel", host.photo, Activity.RESULT_CANCELED), Triple("empty", null, Activity.RESULT_OK))) {
                host.photo = bytes; val a = Answer(); capture.start(a); val target = host.request!!.getParcelableExtra<Uri>(MediaStore.EXTRA_OUTPUT)!!
                capture.result(code); check(a.answered && a.uris == null) { "$name answers null" }
                check(runCatching { context.contentResolver.openInputStream(target)!!.close() }.isFailure) { "$name removes the file" }
                report["${name}Cleans"] = true
            }
            // Activity recreated while the camera was open: the new instance restores the file name; the page's callback is gone, so the photo is discarded.
            host.photo = null; val first = Answer(); capture.start(first); val file = host.request!!.getParcelableExtra<Uri>(MediaStore.EXTRA_OUTPUT)!!
            val saved = Bundle().also { capture.save(it) }; capture.close(); check(first.answered && first.uris == null)
            val reborn = CameraCapture(FakeCamera(context)).also { it.restore(saved) }
            context.contentResolver.openOutputStream(file, "w")!!.use { it.write(byteArrayOf(1, 2, 3)) }
            reborn.result(Activity.RESULT_OK)
            check(runCatching { context.contentResolver.openInputStream(file)!!.close() }.isFailure) { "A result without a page is discarded" }
            report["recreationDiscards"] = true
            // The real intent: it is started only when CAMERA is granted, because Android refuses it for an app that declares CAMERA without holding it.
            val live = folder.create(); val uri = CaptureFileProvider.uri(live)
            val real = Intent(MediaStore.ACTION_IMAGE_CAPTURE).putExtra(MediaStore.EXTRA_OUTPUT, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            report["realIntentStarted"] = if (cameraGranted) runCatching { context.startActivity(real); true }.getOrElse { check(it !is SecurityException) { "Camera intent refused: $it" }; false } else "skipped: CAMERA not granted"
            Thread.sleep(2500)
            context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
            folder.discard(live)
        } else report["note"] = "No camera app on this device: the button stays hidden"
        return report
    }
}
