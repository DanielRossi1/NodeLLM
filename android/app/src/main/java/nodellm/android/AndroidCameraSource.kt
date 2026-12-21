package nodellm.android

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.display.DisplayManager
import android.media.ExifInterface
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.util.Size
import android.view.Display
import android.view.Surface
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import nodellm.gateway.BuiltinService
import nodellm.gateway.CameraMessages
import nodellm.gateway.CameraSource
import nodellm.gateway.CapturedPhoto
import nodellm.gateway.Facing
import nodellm.gateway.ServiceUnavailable
import nodellm.gateway.ToolImage

/**
 * One still photo with Camera2, no extra library. The camera is picked by LENS_FACING, never by a fixed id. A small YUV
 * stream runs for a few frames so auto exposure and focus settle, then one JPEG is captured and everything is closed.
 * The whole call is bounded by [TOTAL_MILLIS]. No GPS tag is requested, so the JPEG carries no location. It needs the app
 * visible and runs one capture at a time (see [VisibleExclusive]).
 */
internal class AndroidCameraSource(
    private val context: Context,
    private val permissions: AndroidServicePermissions,
    isVisible: () -> Boolean,
) : CameraSource {
    private val gate = VisibleExclusive("camera", isVisible)

    override fun capture(facing: Facing): CapturedPhoto = gate.run {
        permissions.guarded(BuiltinService.CAMERA) {
            try { Session(facing).capture() } catch (error: CameraAccessException) { throw ServiceUnavailable(accessMessage(error)) }
        }
    }

    private fun accessMessage(error: CameraAccessException): String = when (error.reason) {
        CameraAccessException.CAMERA_DISABLED -> CameraMessages.DISABLED
        CameraAccessException.CAMERA_IN_USE, CameraAccessException.MAX_CAMERAS_IN_USE -> CameraMessages.IN_USE
        CameraAccessException.CAMERA_DISCONNECTED -> "The camera was disconnected."
        else -> "The camera could not be opened."
    }

    private inner class Session(private val facing: Facing) {
        private val manager = context.getSystemService(CameraManager::class.java) ?: throw ServiceUnavailable("This phone has no camera service.")
        private val deadline = System.nanoTime() + TOTAL_MILLIS * 1_000_000L
        private val thread = HandlerThread("nodellm-camera").also { it.start() }
        private val handler = Handler(thread.looper)
        private val failure = AtomicReference<ServiceUnavailable?>(null)
        /** Set when the call ends. A camera callback that arrives later closes what it delivers instead of keeping it. */
        private val abandoned = AtomicBoolean(false)
        /** True from openCamera until its callback has run on the camera thread. */
        private val openPending = AtomicBoolean(false)
        @Volatile private var device: CameraDevice? = null
        @Volatile private var captureSession: CameraCaptureSession? = null
        @Volatile private var previewReader: ImageReader? = null
        @Volatile private var stillReader: ImageReader? = null

        fun capture(): CapturedPhoto {
            try {
                val id = pickCamera()
                val characteristics = manager.getCameraCharacteristics(id)
                val map = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: throw ServiceUnavailable("This camera reports no output sizes.")
                val stillSize = chooseStillSize(map.getOutputSizes(ImageFormat.JPEG)?.toList().orEmpty())
                val previewSize = map.getOutputSizes(ImageFormat.YUV_420_888)?.minByOrNull { it.width.toLong() * it.height } ?: throw ServiceUnavailable("This camera cannot run a preview.")
                val still = ImageReader.newInstance(stillSize.width, stillSize.height, ImageFormat.JPEG, 1).also { stillReader = it }
                val preview = ImageReader.newInstance(previewSize.width, previewSize.height, ImageFormat.YUV_420_888, 2).also { previewReader = it }
                preview.setOnImageAvailableListener({ reader -> runCatching { reader.acquireLatestImage()?.close() } }, handler)
                val photo = AtomicReference<ByteArray?>(null)
                val photoReady = CountDownLatch(1)
                still.setOnImageAvailableListener({ reader ->
                    runCatching {
                        reader.acquireLatestImage()?.use { image ->
                            val buffer = image.planes[0].buffer
                            photo.set(ByteArray(buffer.remaining()).also { buffer.get(it) })
                        }
                    }
                    photoReady.countDown()
                }, handler)

                val opened = openDevice(id)
                val session = createSession(opened, listOf(preview.surface, still.surface))
                settleExposure(opened, session, preview.surface, characteristics)
                val orientation = jpegOrientation(characteristics)
                val request = opened.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                    addTarget(still.surface)
                    set(CaptureRequest.JPEG_ORIENTATION, orientation)
                    set(CaptureRequest.JPEG_QUALITY, JPEG_QUALITY)
                    set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                    set(CaptureRequest.CONTROL_AF_MODE, afMode(characteristics))
                }
                session.stopRepeating()
                session.capture(request.build(), object : CameraCaptureSession.CaptureCallback() {
                    override fun onCaptureFailed(s: CameraCaptureSession, r: CaptureRequest, f: android.hardware.camera2.CaptureFailure) {
                        failure.compareAndSet(null, ServiceUnavailable("The camera could not take the photo.")); photoReady.countDown()
                    }
                }, handler)
                if (!photoReady.await(remaining(), TimeUnit.MILLISECONDS)) throw ServiceUnavailable("The camera did not deliver the photo in time.")
                failure.get()?.let { throw it }
                val bytes = photo.get() ?: throw ServiceUnavailable("The camera returned no photo.")
                return finish(bytes)
            } finally { close() }
        }

        private fun pickCamera(): String {
            val wanted = if (facing == Facing.FRONT) CameraCharacteristics.LENS_FACING_FRONT else CameraCharacteristics.LENS_FACING_BACK
            return manager.cameraIdList.firstOrNull { manager.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == wanted }
                ?: throw ServiceUnavailable("This phone has no ${facing.wireName} camera.")
        }

        /** The largest JPEG size whose longer edge is at most [MAX_EDGE]; the smallest one if none fits. */
        private fun chooseStillSize(sizes: List<Size>): Size {
            if (sizes.isEmpty()) throw ServiceUnavailable("This camera cannot take JPEG photos.")
            return sizes.filter { maxOf(it.width, it.height) <= MAX_EDGE }.maxByOrNull { it.width.toLong() * it.height }
                ?: sizes.minBy { it.width.toLong() * it.height }
        }

        private fun remaining(): Long {
            val millis = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())
            if (millis <= 0) throw ServiceUnavailable("The camera took too long to respond.")
            return millis
        }

        private fun openDevice(id: String): CameraDevice {
            val opened = CountDownLatch(1)
            val callback = object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) { device = camera; openFinished(); opened.countDown() }
                override fun onDisconnected(camera: CameraDevice) {
                    camera.close(); failure.compareAndSet(null, ServiceUnavailable("The camera was disconnected.")); openFinished(); opened.countDown()
                }
                override fun onError(camera: CameraDevice, error: Int) {
                    camera.close(); failure.compareAndSet(null, ServiceUnavailable(deviceError(error))); openFinished(); opened.countDown()
                }
            }
            openPending.set(true)
            try { manager.openCamera(id, callback, handler) } catch (error: Throwable) { openPending.set(false); throw error }
            if (!opened.await(remaining(), TimeUnit.MILLISECONDS)) throw ServiceUnavailable("The camera did not open in time.")
            failure.get()?.let { throw it }
            return device ?: throw ServiceUnavailable("The camera could not be opened.")
        }

        /**
         * Runs on the camera thread when openCamera has answered. If the call was already abandoned (its wait timed out),
         * the late device is closed here and the thread is quit, since no further callback is needed.
         */
        private fun openFinished() {
            openPending.set(false)
            if (abandoned.get()) { closeOpened(); quitThread() }
        }

        private fun deviceError(error: Int): String = when (error) {
            CameraDevice.StateCallback.ERROR_CAMERA_IN_USE, CameraDevice.StateCallback.ERROR_MAX_CAMERAS_IN_USE -> CameraMessages.IN_USE
            CameraDevice.StateCallback.ERROR_CAMERA_DISABLED -> CameraMessages.DISABLED
            else -> "The camera failed (code $error)."
        }

        @Suppress("DEPRECATION") // SessionConfiguration needs API 28; minSdk is 26.
        private fun createSession(opened: CameraDevice, surfaces: List<Surface>): CameraCaptureSession {
            val ready = CountDownLatch(1)
            opened.createCaptureSession(surfaces, object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(session: CameraCaptureSession) {
                    captureSession = session
                    if (abandoned.get()) runCatching { session.close() }
                    ready.countDown()
                }
                override fun onConfigureFailed(session: CameraCaptureSession) {
                    failure.compareAndSet(null, ServiceUnavailable("The camera could not be configured.")); ready.countDown()
                }
            }, handler)
            if (!ready.await(remaining(), TimeUnit.MILLISECONDS)) throw ServiceUnavailable("The camera did not start in time.")
            failure.get()?.let { throw it }
            return captureSession ?: throw ServiceUnavailable("The camera could not be configured.")
        }

        /** Runs the preview stream until auto exposure settles (and focus, when the camera has it) or [SETTLE_MILLIS] pass; the photo is taken either way. */
        private fun settleExposure(opened: CameraDevice, session: CameraCaptureSession, surface: Surface, characteristics: CameraCharacteristics) {
            val settled = CountDownLatch(1)
            val frames = AtomicInteger()
            val focusing = afMode(characteristics) != CaptureRequest.CONTROL_AF_MODE_OFF
            val request = opened.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                addTarget(surface)
                set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                set(CaptureRequest.CONTROL_AF_MODE, afMode(characteristics))
            }
            session.setRepeatingRequest(request.build(), object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(s: CameraCaptureSession, r: CaptureRequest, result: TotalCaptureResult) {
                    val ae = result.get(CaptureResult.CONTROL_AE_STATE)
                    val af = result.get(CaptureResult.CONTROL_AF_STATE)
                    val exposureSettled = ae == null || ae == CaptureResult.CONTROL_AE_STATE_CONVERGED || ae == CaptureResult.CONTROL_AE_STATE_FLASH_REQUIRED || ae == CaptureResult.CONTROL_AE_STATE_LOCKED
                    val focusSettled = !focusing || af == null || af == CaptureResult.CONTROL_AF_STATE_PASSIVE_FOCUSED || af == CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED
                    if (frames.incrementAndGet() >= MIN_FRAMES && exposureSettled && focusSettled) settled.countDown()
                }
            }, handler)
            // A bounded wait that never fails the call: when nothing settles the photo is taken with the current exposure.
            settled.await(minOf(SETTLE_MILLIS, remaining()), TimeUnit.MILLISECONDS)
        }

        private fun afMode(characteristics: CameraCharacteristics): Int {
            val modes = characteristics.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES) ?: return CaptureRequest.CONTROL_AF_MODE_OFF
            return if (CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE in modes) CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE else CaptureRequest.CONTROL_AF_MODE_OFF
        }

        /** JPEG_ORIENTATION so the photo is upright for the current display rotation: the sensor angle plus or minus the display angle by lens side. */
        private fun jpegOrientation(characteristics: CameraCharacteristics): Int {
            val sensor = characteristics.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0
            val display = context.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)
            val degrees = when (display?.rotation) { Surface.ROTATION_90 -> 90; Surface.ROTATION_180 -> 180; Surface.ROTATION_270 -> 270; else -> 0 }
            return if (facing == Facing.FRONT) (sensor + degrees) % 360 else (sensor - degrees + 360) % 360
        }

        /**
         * The JPEG as delivered only when it needs no turn and fits the tool's image limit. Otherwise it is decoded, turned upright with
         * the EXIF orientation read from this same JPEG and re-encoded (halved too when it is large), so the result always has upright
         * pixels and no orientation tag: a vision model reads pixels, not tags, and would otherwise see a tagged photo sideways.
         */
        private fun finish(bytes: ByteArray): CapturedPhoto {
            val stored = jpegBounds(bytes)
            val plan = PhotoOrientation.plan(exifOrientation(bytes), bytes.size, ToolImage.MAXIMUM_BYTES * 3 / 4)
            if (!plan.reencode) return CapturedPhoto(bytes, stored.width, stored.height)
            val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: throw ServiceUnavailable("The photo could not be decoded.")
            // The first pass keeps the size the plan chose; a result still over the limit is tried once more at half size.
            var scale = plan.scale
            try { while (true) {
                val matrix = uprightMatrix(plan.upright).apply { if (scale != 1f) postScale(scale, scale) }
                val scaled = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
                try {
                    val out = ByteArrayOutputStream()
                    scaled.compress(Bitmap.CompressFormat.JPEG, REENCODE_QUALITY, out)
                    val encoded = out.toByteArray()
                    if (encoded.size <= ToolImage.MAXIMUM_BYTES) return CapturedPhoto(encoded, scaled.width, scaled.height)
                    if (scale <= 0.5f) throw ServiceUnavailable("The photo is too large to return.")
                } finally { if (scaled !== decoded) scaled.recycle() }
                scale *= 0.5f
            } } finally { decoded.recycle() }
        }

        /** The EXIF orientation the JPEG declares; a missing tag means NORMAL. The HAL may already have turned the pixels. */
        private fun exifOrientation(bytes: ByteArray): Int = try {
            ExifInterface(ByteArrayInputStream(bytes)).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        } catch (error: IOException) {
            throw ServiceUnavailable("The photo metadata could not be read.")
        }

        /** Stored pixel size from the JPEG header, without decoding the pixels. */
        private fun jpegBounds(bytes: ByteArray): Size {
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
            if (options.outWidth <= 0 || options.outHeight <= 0) throw ServiceUnavailable("The photo could not be decoded.")
            return Size(options.outWidth, options.outHeight)
        }

        private fun close() {
            abandoned.set(true)
            // Read before closing: a pending open is finished by openFinished, which closes the device it receives.
            val pending = openPending.get()
            closeOpened()
            if (!pending) quitThread()
        }

        /** Closes everything held so far. Safe to call more than once and from any thread. */
        private fun closeOpened() {
            runCatching { captureSession?.stopRepeating() }
            runCatching { captureSession?.close() }
            runCatching { device?.close() }
            runCatching { previewReader?.close() }
            runCatching { stillReader?.close() }
        }

        /** Quitting is deferred while an open is pending, because a late device callback would otherwise be dropped. */
        private fun quitThread() { thread.quitSafely() }
    }

    private fun uprightMatrix(upright: PhotoOrientation.Upright): Matrix = Matrix().apply {
        setRotate(upright.degrees.toFloat())
        if (upright.mirrored) postScale(-1f, 1f)
    }

    private companion object {
        const val TOTAL_MILLIS = 10_000L
        const val SETTLE_MILLIS = 3_000L
        const val MIN_FRAMES = 8
        const val MAX_EDGE = 1920
        const val JPEG_QUALITY: Byte = 90
        const val REENCODE_QUALITY = 85
    }
}
