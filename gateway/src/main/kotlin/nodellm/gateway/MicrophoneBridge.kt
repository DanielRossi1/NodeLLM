package nodellm.gateway

import com.google.gson.JsonObject
import java.util.Locale

/** The text the speech engine heard. [language] is the code it decoded in, or null when it reports none. */
data class Transcript(val text: String, val language: String?, val durationSeconds: Double)

/** Loudness of one recording: dBFS relative to full scale (0 is the loudest possible sample). NOT calibrated dB SPL. */
data class SoundLevel(val averageDbfs: Double, val peakDbfs: Double, val seconds: Int)

/** One recording: mono PCM16 samples in order at [sampleRate]. */
class CapturedAudio(val samples: ShortArray, val sampleRate: Int) {
    val seconds: Double get() = samples.size.toDouble() / sampleRate
}

/**
 * How the phone microphone is read for one recording. [CONVERSATION] is the speech input (platform processing such as echo
 * and noise control stays on, which suits recognition). [RAW] is the microphone signal with no processing, for loudness.
 * A platform without a raw input reads the plain microphone; the choice never changes the gate, permission or visibility rules.
 */
enum class MicrophoneInput { CONVERSATION, RAW }

/**
 * The phone microphone, used only during one tool call: it captures and nothing else. Recognition is a separate step
 * ([MicrophoneTranscription]) that runs on the node's speech queue. Throws [ServicePermissionDenied] without the microphone
 * permission and [ServiceUnavailable] when the phone cannot record now (not visible, busy, muted).
 */
interface MicrophoneSource {
    /** Records up to [maxSeconds] of audio during the call, read as [input] asks. */
    fun record(maxSeconds: Int, input: MicrophoneInput): CapturedAudio

    companion object {
        /** Placeholder until a platform implements the source; every call answers that the device cannot provide it. */
        val UNIMPLEMENTED: MicrophoneSource = object : MicrophoneSource {
            override fun record(maxSeconds: Int, input: MicrophoneInput): CapturedAudio = throw ServiceUnavailable(NOT_IMPLEMENTED_ON_PLATFORM)
        }
    }
}

/** The microphone_transcribe and microphone_level tools: short recordings during the call only, results as plain text. */
internal object MicrophoneBridge {
    const val MAX_TRANSCRIPT_SECONDS = 30
    const val DEFAULT_TRANSCRIPT_SECONDS = 10
    const val MAX_LEVEL_SECONDS = 10
    const val DEFAULT_LEVEL_SECONDS = 3
    const val MAX_TRANSCRIPT_CHARACTERS = 4_000
    const val MAX_LANGUAGE_CHARACTERS = 35
    const val NO_AUDIO = "No audio was received from the microphone."
    const val MUTED = "The microphone returned only digital silence. It may be turned off in the phone's privacy settings (Quick settings > Microphone access)."
    const val NO_SPEECH = "No speech was heard."
    private val LANGUAGE = Regex("[A-Za-z]{2,3}(-[A-Za-z0-9]{1,8})*")
    private const val FULL_SCALE = 32_768.0
    private const val FLOOR_DBFS = -120.0

    fun transcribeTool(transcription: MicrophoneTranscription) = BuiltinTool("microphone_transcribe",
        "Transcribes speech from the phone microphone on the device, up to 30 seconds. It records only during this call. Use for what was just said nearby. Not for audio files or calls.",
        """{"type":"object","properties":{"max_seconds":{"type":"integer","minimum":1,"maximum":$MAX_TRANSCRIPT_SECONDS,"description":"Seconds to listen, 1 to 30; default 10"},"language":{"type":"string","description":"Optional BCP-47 language tag such as en-US or it-IT"}}}""",
        BuiltinService.MICROPHONE) { arguments ->
        val seconds = BuiltinToolSet.integer(arguments, "max_seconds", DEFAULT_TRANSCRIPT_SECONDS, 1..MAX_TRANSCRIPT_SECONDS)
        val language = optionalLanguage(arguments)
        transcriptText(transcription.transcribe(seconds, language), seconds)
    }

    fun levelTool(source: MicrophoneSource) = BuiltinTool("microphone_level",
        "Raw microphone loudness (no processing) over 1 to 10 seconds: average and peak in dBFS, relative to full scale, not dB SPL. Records only during this call. Use for loudness. Not for identifying sounds.",
        """{"type":"object","properties":{"seconds":{"type":"integer","minimum":1,"maximum":$MAX_LEVEL_SECONDS,"description":"Seconds to measure, 1 to 10; default 3"}}}""",
        BuiltinService.MICROPHONE) { arguments ->
        val seconds = BuiltinToolSet.integer(arguments, "seconds", DEFAULT_LEVEL_SECONDS, 1..MAX_LEVEL_SECONDS)
        levelText(levelOf(recorded(source, seconds, MicrophoneInput.RAW), seconds))
    }

    /** One checked recording: no samples or only digital silence are refused, so no empty result reaches the speech engine or the level. */
    internal fun recorded(source: MicrophoneSource, seconds: Int, input: MicrophoneInput): CapturedAudio {
        val audio = source.record(seconds, input)
        if (audio.samples.isEmpty()) throw ServiceUnavailable(NO_AUDIO)
        if (audio.samples.all { it.toInt() == 0 }) throw ServiceUnavailable(MUTED)
        return audio
    }

    /** The optional language: absent is null; present must be a BCP-47-shaped tag of at most 35 characters. */
    internal fun optionalLanguage(arguments: JsonObject): String? {
        if (arguments.get("language") == null) return null
        val language = BuiltinToolSet.string(arguments, "language", MAX_LANGUAGE_CHARACTERS)
        require(LANGUAGE.matches(language)) { "language must be a BCP-47 tag such as en-US" }
        require(SpeechLanguage.accepts(language)) { SpeechLanguage.UNSUPPORTED }
        return language
    }

    internal fun transcriptText(transcript: Transcript, seconds: Int): String {
        val heard = transcript.text.trim()
        if (heard.isEmpty()) return NO_SPEECH
        val language = transcript.language?.takeIf { it.isNotBlank() } ?: "not reported"
        val body = if (heard.length > MAX_TRANSCRIPT_CHARACTERS) heard.take(MAX_TRANSCRIPT_CHARACTERS) + " [cut]" else heard
        return "Transcript of up to $seconds seconds (on-device, language: $language, ${duration(transcript.durationSeconds)} s recorded):\n$body"
    }

    /** dBFS average (RMS) and peak of a recording; silence is floored at -120 dBFS so the values stay finite. */
    internal fun levelOf(audio: CapturedAudio, seconds: Int): SoundLevel {
        var sumSquares = 0.0
        var peak = 0
        for (sample in audio.samples) {
            val value = sample.toInt()
            sumSquares += value.toDouble() * value
            val magnitude = if (value == Short.MIN_VALUE.toInt()) FULL_SCALE.toInt() else kotlin.math.abs(value)
            if (magnitude > peak) peak = magnitude
        }
        val rms = kotlin.math.sqrt(sumSquares / audio.samples.size)
        return SoundLevel(dbfs(rms), dbfs(peak.toDouble()), seconds)
    }

    internal fun levelText(level: SoundLevel): String {
        require(level.averageDbfs.isFinite() && level.peakDbfs.isFinite() && level.averageDbfs <= 0.0 && level.peakDbfs <= 0.0) {
            "The microphone level is not a valid dBFS value"
        }
        return "Sound level over ${level.seconds} seconds (dBFS: relative to full scale, not calibrated dB SPL):\n" +
            "average: ${decibels(level.averageDbfs)} dBFS\npeak: ${decibels(level.peakDbfs)} dBFS"
    }

    private fun dbfs(amplitude: Double): Double = (20 * kotlin.math.log10(amplitude / FULL_SCALE)).coerceIn(FLOOR_DBFS, 0.0)
    private fun duration(seconds: Double): String = String.format(Locale.ROOT, "%.1f", seconds.coerceAtLeast(0.0))
    private fun decibels(value: Double): String = String.format(Locale.ROOT, "%.1f", value)
}
