package nodellm.android

import android.content.Context
import java.util.ArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import nodellm.gateway.BuiltinService
import nodellm.gateway.CaptureSink
import nodellm.gateway.CaptureUnavailable
import nodellm.gateway.CapturedAudio
import nodellm.gateway.MicrophoneInput
import nodellm.gateway.MicrophoneSource
import nodellm.gateway.ServiceUnavailable

/**
 * The microphone during one tool call, capture only: 16 kHz mono PCM16 from [AndroidAudioCapture]. [MicrophoneInput.CONVERSATION]
 * is the hands-free capture (speech input); [MicrophoneInput.RAW] reads the unprocessed signal for loudness. Both run inside the
 * one microphone gate ([gate]) and only one of them records at a time.
 * The recording needs the visible app ([isVisible]): Android refuses background microphone use to an app without a
 * microphone foreground service, which this app does not declare. Recognition is not done here; see MicrophoneTranscription.
 */
internal class AndroidMicrophoneSource(
    private val context: Context,
    private val permissions: AndroidServicePermissions,
    private val gate: VisibleExclusive,
    private val isVisible: () -> Boolean,
) : MicrophoneSource {
    override fun record(maxSeconds: Int, input: MicrophoneInput): CapturedAudio =
        permissions.guarded(BuiltinService.MICROPHONE) { capture(maxSeconds, input.captureSource()) }

    private fun MicrophoneInput.captureSource(): CaptureSource = when (this) {
        MicrophoneInput.CONVERSATION -> CaptureSource.CONVERSATION
        MicrophoneInput.RAW -> CaptureSource.RAW
    }

    /** Ends at [maxSeconds] of audio, at a failure, or at the bound; a partial recording after the bound is kept. */
    private fun capture(maxSeconds: Int, source: CaptureSource): CapturedAudio {
        val clip = ClipCollector(maxSeconds * SAMPLE_RATE)
        val capture = AndroidAudioCapture(context, gate, isVisible, source)
        try {
            // start() is inside the try: an interrupt while it waits must still release the microphone.
            try {
                capture.start(clip)
            } catch (error: CaptureUnavailable) {
                throw ServiceUnavailable(error.message ?: "The microphone could not be opened.")
            }
            clip.awaitDone(maxSeconds * 1000L + RESULT_MARGIN_MILLIS)
        } finally {
            capture.stop()
        }
        clip.failure()?.let { throw ServiceUnavailable(it) }
        val samples = clip.samples()
        if (samples.isNotEmpty() && samples.all { it.toInt() == 0 }) capture.routeFailed() // the route went dead: probe again next time
        return CapturedAudio(samples, SAMPLE_RATE)
    }

    /** Keeps up to [capacity] samples from the capture thread; [awaitDone] wakes when full, failed, or at the caller's bound. */
    private class ClipCollector(private val capacity: Int) : CaptureSink {
        private val lock = Any()
        private val clips = ArrayList<ShortArray>()
        private val done = CountDownLatch(1)
        private var count = 0
        private var problem: String? = null

        override fun ready(extras: Map<String, Any?>) = Unit

        override fun audio(samples: ShortArray) {
            synchronized(lock) {
                val take = minOf(samples.size, capacity - count)
                if (take > 0) { clips.add(samples.copyOf(take)); count += take }
                if (count >= capacity) done.countDown()
            }
        }

        override fun failed(message: String) {
            synchronized(lock) { problem = message }
            done.countDown()
        }

        fun awaitDone(millis: Long) { done.await(millis, TimeUnit.MILLISECONDS) }

        fun failure(): String? = synchronized(lock) { problem }

        fun samples(): ShortArray = synchronized(lock) {
            val out = ShortArray(count)
            var offset = 0
            for (clip in clips) { clip.copyInto(out, offset); offset += clip.size }
            out
        }
    }

    private companion object {
        const val SAMPLE_RATE = AndroidAudioCapture.SAMPLE_RATE
        const val RESULT_MARGIN_MILLIS = 4_000L
    }
}
