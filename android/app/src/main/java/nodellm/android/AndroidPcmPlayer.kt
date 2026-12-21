package nodellm.android

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log
import nodellm.gateway.PcmPlayer

/**
 * Streams synthesised mono float audio to an [AudioTrack] (docs/tts-plan.md): media usage with speech content, so it follows the media volume the user sets (the assistant
 * stream has its own, much lower index on some phones: measured 5/15 on speaker while media was at 15/15) and the loudspeaker rather than the in-call stream; the track is opened by the first write at the engine's own
 * sample rate (no resampling). [stop] flushes at once (barge-in). One instance plays one answer.
 */
internal class AndroidPcmPlayer : PcmPlayer {
    private val lock = Any()
    private var track: AudioTrack? = null
    private var rate = 0
    private var written = 0L
    @Volatile private var stopped = false
    /** Frames the device had played when [stop] flushed it (the head position restarts at zero after a flush); -1 while not stopped. */
    private var playedAtStop = -1L

    override fun write(samples: FloatArray, sampleRate: Int): Boolean {
        if (stopped) return false
        // Only the one writer thread opens the track, and it does so outside the lock: building an AudioTrack can take long, and stop() (barge-in)
        // must not wait behind it. A stop that came meanwhile releases the new track instead of keeping it.
        var target = synchronized(lock) { track }
        if (target == null) {
            val opened = open(sampleRate)
            val keep = synchronized(lock) { if (stopped) false else { track = opened; rate = sampleRate; true } }
            if (!keep) { runCatching { opened.stop() }; runCatching { opened.release() }; return false }
            target = opened
        }
        check(sampleRate == rate) { "The sample rate changed during one answer" }
        var offset = 0
        while (offset < samples.size) {
            if (stopped) return false
            val count = target.write(samples, offset, samples.size - offset, AudioTrack.WRITE_BLOCKING)
            if (count < 0) return false
            offset += count
            written += count // counted as the device takes it: a long chunk stopped halfway (barge-in) still reports what was queued
        }
        return !stopped
    }

    private fun open(sampleRate: Int): AudioTrack {
        val format = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_FLOAT).setSampleRate(sampleRate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build()
        val minimum = AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)
        check(minimum > 0) { "This phone cannot play $sampleRate Hz audio" }
        return AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(format).setBufferSizeInBytes(maxOf(minimum, sampleRate * BYTES_PER_SAMPLE * BUFFER_SECONDS)).setTransferMode(AudioTrack.MODE_STREAM).build().also { it.play() }
    }

    override fun finish() {
        val current = synchronized(lock) { track } ?: return
        val deadline = System.nanoTime() + 5_000_000_000L + written * 1_000_000_000L / maxOf(rate, 1)
        while (!stopped && System.nanoTime() < deadline) {
            if (current.playbackHeadPosition.toLong() and 0xFFFFFFFFL >= written) return
            Thread.sleep(20)
        }
    }

    override fun stop() {
        stopped = true
        synchronized(lock) { track?.let { playedAtStop = it.playbackHeadPosition.toLong() and 0xFFFFFFFFL; runCatching { it.pause(); it.flush() } } }
    }

    override fun close() {
        stopped = true
        synchronized(lock) {
            track?.let { Log.i("NodeLLM.Tts", "playback underruns=${it.underrunCount} playedMs=${(if (playedAtStop >= 0) playedAtStop else it.playbackHeadPosition.toLong() and 0xFFFFFFFFL) * 1000L / maxOf(rate, 1)} queuedMs=${written * 1000L / maxOf(rate, 1)} bufferMs=${it.bufferSizeInFrames * 1000L / maxOf(rate, 1)}"); runCatching { it.stop() }; runCatching { it.release() } }
            track = null
        }
    }

    private companion object {
        const val BYTES_PER_SAMPLE = 4 // ENCODING_PCM_FLOAT
        /** One second of device buffer: enough to ride out a scheduling hiccup of the synthesis thread without a gap, small enough that barge-in flushes at once. */
        const val BUFFER_SECONDS = 1
    }
}
