package nodellm.android

import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AudioEffect
import android.media.audiofx.NoiseSuppressor
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import nodellm.gateway.AudioCapture
import nodellm.gateway.CaptureSink
import nodellm.gateway.CaptureUnavailable
import nodellm.gateway.CaptureRoute
import nodellm.gateway.CaptureRoutePlan
import nodellm.gateway.CaptureSourceIds
import nodellm.gateway.MicrophoneRouteCache
import nodellm.gateway.MicrophoneRouteSelector
import nodellm.gateway.PcmDownsampler
import nodellm.gateway.RouteSelection
import nodellm.gateway.RouteStream
import nodellm.gateway.ServiceUnavailable

/**
 * Which input the capture reads. [CONVERSATION] is the hands-free source (VOICE_COMMUNICATION with the echo canceller and noise
 * suppressor attached when the device offers them). [RAW] reads the microphone with no effects: UNPROCESSED when the device reports
 * unprocessed capture support, otherwise the plain MIC source. Both run in the same microphone gate and stop under the same rules.
 */
enum class CaptureSource { CONVERSATION, RAW }

/**
 * Microphone capture for hands-free: AudioRecord on VOICE_COMMUNICATION (the platform's echo-controlled source), 16 kHz mono
 * PCM16, with AcousticEchoCanceler and NoiseSuppressor attached when the device offers them. The whole session runs inside the
 * app's one microphone gate ([VisibleExclusive]): it needs the visible app, it excludes the microphone tools while it records,
 * and it stops and reports as soon as the app is no longer visible, the permission is revoked, or reading fails. Android refuses
 * background microphone use without a foreground service of type microphone, which this app does not declare.
 * [stop] releases the AudioRecord and the effects (on the capture thread) and is safe to call from the capture thread itself.
 */
internal class AndroidAudioCapture(private val context: Context, private val gate: VisibleExclusive, private val isVisible: () -> Boolean,
                                   private val source: CaptureSource = CaptureSource.CONVERSATION) : AudioCapture {
    private val stopRequested = AtomicBoolean(false)
    @Volatile private var thread: Thread? = null
    @Volatile private var activeRecord: AudioRecord? = null

    override fun start(sink: CaptureSink) {
        if (thread != null) throw CaptureUnavailable("The microphone is already capturing.")
        stopRequested.set(false)
        val opened = CountDownLatch(1)
        var problem: String? = null
        val worker = Thread({
            try {
                gate.run { capture(sink, { opened.countDown() }) }
            } catch (error: ServiceUnavailable) {
                if (opened.count > 0) { problem = error.message; opened.countDown() } else sink.failed(error.message ?: "The microphone stopped.")
            } catch (error: CaptureUnavailable) {
                if (opened.count > 0) { problem = error.message; opened.countDown() } else sink.failed(error.message ?: "The microphone stopped.")
            } catch (error: Throwable) { // a driver or JNI failure is not always a RuntimeException: it must still end the session with a message, never a dead thread
                android.util.Log.w("NodeLLM", "Hands-free capture failed: ${error.javaClass.name}")
                if (opened.count > 0) { problem = "The microphone could not be opened."; opened.countDown() } else sink.failed("The microphone stopped unexpectedly.")
            } finally {
                // A stop during the probe returns without opening: release start() now instead of after its wait bound.
                if (opened.count > 0) { if (problem == null) problem = STOPPED_WHILE_OPENING; opened.countDown() }
                synchronized(this) { if (thread === Thread.currentThread()) { thread = null; activeRecord = null } }
            }
        }, "nodellm-handsfree-capture").apply { isDaemon = true }
        thread = worker
        worker.start()
        val ready = try { opened.await(OPEN_WAIT_SECONDS, TimeUnit.SECONDS) } catch (error: InterruptedException) {
            // The caller was interrupted while the worker may still hold the microphone: stop and release it before giving up.
            stopRequested.set(true)
            runCatching { worker.join(JOIN_MILLIS) }
            throw error
        }
        if (!ready) { stopRequested.set(true); throw CaptureUnavailable("The microphone did not open in time.") }
        problem?.let { throw CaptureUnavailable(it) }
    }

    override fun stop() {
        stopRequested.set(true)
        val worker = thread ?: return
        if (worker === Thread.currentThread()) return
        runCatching { worker.join(JOIN_MILLIS) }
        if (worker.isAlive) {
            // The thread is stuck in the driver: release the device from here (this also unblocks the read) and forget the thread,
            // so the next start is not refused as "already capturing" forever.
            runCatching { activeRecord?.stop() }; runCatching { activeRecord?.release() }
            synchronized(this) { if (thread === worker) thread = null; activeRecord = null }
        }
    }

    /** The session ended on digital silence from this capture's route: forget it so the next capture probes again. */
    override fun routeFailed() { routeCache(context).forget(source.name) }

    private fun granted() = context.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /**
     * The routes to try, best first. Some audio drivers reject a stream (the 16 kHz VOICE_COMMUNICATION one on a Snapdragon HAL,
     * kernel `capture_prepare` -22) while AudioRecord still reports "recording" and returns zero-filled buffers, so
     * [MicrophoneRouteSelector] accepts a route only when it yields a non-zero sample. The echo-controlled source comes first, at the
     * device's native rate (downsampled here) and at 16 kHz, then VOICE_RECOGNITION at 16 kHz (no resampling), at the native rate, and the plain MIC.
     * The route that worked last is stored per device build ([routeCache]) and tried first by every capture path; a stored route that is
     * not the best-ranked is re-probed periodically so the echo-controlled source is regained after a transient failure.
     */
    private fun routes(): List<CaptureRoute> {
        val native = (context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager)
            ?.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)?.toIntOrNull()?.takeIf { it in 16_000..96_000 } ?: NATIVE_RATE
        val ids = CaptureSourceIds(MediaRecorder.AudioSource.VOICE_COMMUNICATION, MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.MIC)
        return when (source) {
            CaptureSource.CONVERSATION -> CaptureRoutePlan.conversation(ids, native, SAMPLE_RATE)
            CaptureSource.RAW -> {
                val raw = rawAudioSource()
                CaptureRoutePlan.raw(ids, raw, if (raw == MediaRecorder.AudioSource.UNPROCESSED) "UNPROCESSED" else "MIC", native, SAMPLE_RATE)
            }
        }
    }

    /** An open AudioRecord for one route, with the effects attached to it. */
    private class AudioRecordStream(val record: AudioRecord, val effects: List<AudioEffect>, val echo: Boolean, val noise: Boolean) : RouteStream {
        override fun read(buffer: ShortArray): Int = record.read(buffer, 0, buffer.size, AudioRecord.READ_NON_BLOCKING)
        override fun close() {
            runCatching { record.stop() }
            effects.forEach { runCatching { it.release() } }
            record.release()
        }
    }

    /** Opens and starts [route]; null (everything released) when the platform refuses it. */
    private fun open(route: CaptureRoute): RouteStream? {
        val minimum = AudioRecord.getMinBufferSize(route.rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minimum <= 0) return null
        val record = try {
            AudioRecord(route.source, route.rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minimum * 2, route.rate / 2 * 2))
        } catch (_: SecurityException) { throw CaptureUnavailable(NO_PERMISSION) } catch (_: IllegalArgumentException) { return null }
        val effects = ArrayList<AudioEffect>()
        var echo = false; var noise = false
        try {
            if (record.state != AudioRecord.STATE_INITIALIZED) { record.release(); return null }
            if (source == CaptureSource.CONVERSATION) {
                // The canceller is tried on every conversation route: a phone whose HAL rejects VOICE_COMMUNICATION captures with VOICE_RECOGNITION,
                // which has no platform echo control of its own. Hands-free allows barge-in only when this attached and is enabled.
                echo = attach(effects, AcousticEchoCanceler.isAvailable()) { AcousticEchoCanceler.create(record.audioSessionId) }
                if (route.source == MediaRecorder.AudioSource.VOICE_COMMUNICATION) noise = attach(effects, NoiseSuppressor.isAvailable()) { NoiseSuppressor.create(record.audioSessionId) }
            }
            record.startRecording()
            if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) { effects.forEach { runCatching { it.release() } }; record.release(); return null }
        } catch (_: IllegalStateException) {
            effects.forEach { runCatching { it.release() } }; runCatching { record.release() }; return null
        }
        return AudioRecordStream(record, effects, echo, noise)
    }

    private fun capture(sink: CaptureSink, opened: () -> Unit) {
        if (!granted()) throw CaptureUnavailable(NO_PERMISSION)
        val routes = routes()
        val selector = MicrophoneRouteSelector(::open, { android.util.Log.i("NodeLLM", "Microphone $it") })
        val cache = routeCache(context)
        val now = System.currentTimeMillis()
        val cached = cache.startingRoute(source.name, routes, now)
        val chosen: RouteSelection.Chosen = when (val selection = selector.select(routes, cached, stopRequested::get)) {
            is RouteSelection.Chosen -> selection
            is RouteSelection.Stopped -> return // stopped while probing: nothing was learned about the routes
            is RouteSelection.Silent -> {
                // Digital silence everywhere (microphone privacy switch): keep the first route so the session's own silence rule reports it.
                cache.forget(source.name)
                val stream = open(routes.first()) ?: throw CaptureUnavailable("The microphone could not be opened.")
                RouteSelection.Chosen(routes.first(), stream, ShortArray(0))
            }
            is RouteSelection.Unavailable -> {
                cache.forget(source.name)
                android.util.Log.w("NodeLLM", "Microphone produced no audio on any route: ${selection.tried}")
                throw CaptureUnavailable("The microphone opened but delivered no audio. Another app may be using it, or the phone's audio driver refused the stream.")
            }
        }
        val stream = chosen.stream as AudioRecordStream
        // A stored route that was trusted as is keeps its counters; anything else (first probe, a re-probe, a different route) is stored.
        if (chosen.initial.isNotEmpty() && chosen.route != cached) cache.remember(source.name, routes, chosen.route, now)
        android.util.Log.i("NodeLLM", "Microphone route ${chosen.route.label}@${chosen.route.rate}")
        try {
            val conversation = source == CaptureSource.CONVERSATION
            android.util.Log.i("NodeLLM", "Echo canceller on ${chosen.route.label}: available=${AcousticEchoCanceler.isAvailable()} attached=${stream.echo}")
            sink.ready(mapOf("echoCancellation" to stream.echo, "noiseSuppression" to stream.noise, "echoCancellerAvailable" to (conversation && AcousticEchoCanceler.isAvailable()),
                "noiseSuppressorAvailable" to (conversation && chosen.route.source == MediaRecorder.AudioSource.VOICE_COMMUNICATION && NoiseSuppressor.isAvailable()), "captureSource" to chosen.route.label, "captureRate" to chosen.route.rate))
            opened()
            val resampler = PcmDownsampler(chosen.route.rate, SAMPLE_RATE)
            if (chosen.initial.isNotEmpty()) resampler.feed(chosen.initial).let { if (it.isNotEmpty()) sink.audio(it) }
            readLoop(stream.record, sink, resampler)
        } finally {
            stream.close()
        }
    }

    /** Creates and enables one effect; true only when the device offers it and it is now enabled. */
    private fun attach(effects: MutableList<AudioEffect>, available: Boolean, create: () -> AudioEffect?): Boolean {
        if (!available) return false
        val effect = runCatching(create).getOrNull() ?: return false
        effects.add(effect)
        return runCatching { effect.setEnabled(true) == AudioEffect.SUCCESS && effect.enabled }.getOrDefault(false)
    }

    /** UNPROCESSED only when AudioManager reports it; otherwise the plain microphone, which may still carry platform processing. */
    private fun rawAudioSource(): Int {
        val unprocessed = (context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager)
            ?.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true"
        return if (unprocessed) MediaRecorder.AudioSource.UNPROCESSED else MediaRecorder.AudioSource.MIC
    }

    private fun readLoop(record: AudioRecord, sink: CaptureSink, resampler: PcmDownsampler) {
        val buffer = ShortArray(resampler.inputRate / READS_PER_SECOND)
        var lastCheck = System.nanoTime()
        val lastAudio = java.util.concurrent.atomic.AtomicLong(lastCheck)
        val finished = AtomicBoolean(false)
        activeRecord = record
        // A driver that stops delivering without an error leaves the blocking read waiting for ever: a watchdog ends the session instead.
        val watchdog = Thread({
            while (!finished.get() && !stopRequested.get()) {
                try { Thread.sleep(WATCHDOG_POLL_MILLIS) } catch (_: InterruptedException) { return@Thread }
                if (!finished.get() && !stopRequested.get() && System.nanoTime() - lastAudio.get() > STALL_NANOS) {
                    if (finished.compareAndSet(false, true)) { stopRequested.set(true); runCatching { record.stop() }; sink.failed(STALLED) }
                    return@Thread
                }
            }
        }, "nodellm-handsfree-watchdog").apply { isDaemon = true; start() }
        try {
            while (!stopRequested.get()) {
                if (!isVisible()) { sink.failed(NOT_VISIBLE); return }
                val read = record.read(buffer, 0, buffer.size)
                if (stopRequested.get()) return
                if (read < 0) { sink.failed("The microphone could not be read."); return }
                if (read > 0) { lastAudio.set(System.nanoTime()); resampler.feed(buffer, read).let { if (it.isNotEmpty()) sink.audio(it) } }
                val now = System.nanoTime()
                if (now - lastCheck > PERMISSION_CHECK_NANOS) {
                    lastCheck = now
                    if (!granted()) { sink.failed(PERMISSION_REVOKED); return }
                }
            }
        } finally {
            finished.set(true); watchdog.interrupt()
        }
    }

    companion object {
        const val SAMPLE_RATE = 16_000
        private const val READS_PER_SECOND = 25 // 40 ms per read
        private const val NATIVE_RATE = 48_000
        private const val ROUTE_FILE = "microphone-route.json"
        @Volatile private var sharedRouteCache: MicrophoneRouteCache? = null

        /** The one persisted route cache every capture path shares (keyed by the build fingerprint, so an OS update re-probes). */
        private fun routeCache(context: Context): MicrophoneRouteCache = sharedRouteCache ?: synchronized(this) {
            sharedRouteCache ?: MicrophoneRouteCache(nodellm.gateway.fileRecordStore(context.applicationContext.filesDir), ROUTE_FILE, android.os.Build.FINGERPRINT).also { sharedRouteCache = it }
        }
        private const val OPEN_WAIT_SECONDS = 12L // worst case: every route probed ~1.5 s
        private const val JOIN_MILLIS = 2_000L
        private const val STALL_NANOS = 3_000_000_000L // no samples for 3 s while recording: the driver is stuck
        private const val WATCHDOG_POLL_MILLIS = 500L
        const val STALLED = "The microphone stopped delivering audio. Another app may have taken it; start again."
        private const val PERMISSION_CHECK_NANOS = 1_000_000_000L
        private const val STOPPED_WHILE_OPENING = "The microphone was stopped while it was opening."
        const val NO_PERMISSION = "Microphone permission is needed for hands-free. Allow it for NodeLLM in the phone's app settings."
        const val PERMISSION_REVOKED = "Microphone permission was revoked. Hands-free stopped."
        const val NOT_VISIBLE = "Hands-free stopped because NodeLLM is no longer visible. Android does not allow microphone use from the background."
    }
}
