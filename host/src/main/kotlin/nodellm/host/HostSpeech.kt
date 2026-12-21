package nodellm.host

import nodellm.gateway.JobEngine
import nodellm.gateway.SpeechEngineHolder
import nodellm.gateway.SpeechService
import nodellm.gateway.SpeechVadSource
import nodellm.gateway.SpeechVadState
import nodellm.gateway.WhisperRuntime
import nodellm.gateway.whisperSpeechFactory
import java.nio.file.Files
import java.nio.file.Path

/**
 * Speech-to-text on the development host: the native library from `--stt-library` (default `build/stt-host`, see
 * tools/build-stt.sh host) and the model from `--stt-model`. Without them speech reports "not installed"; nothing is downloaded.
 */
object HostSpeech {
    const val DEFAULT_LIBRARY = "build/stt-host/libnodellm-stt.so"
    /** Silero VAD (ggml) fetched and pinned by tools/fetch-stt-vad.py; VAD is on whenever this file exists. */
    const val DEFAULT_VAD_MODEL = "build/stt-models/ggml-silero-v6.2.0.bin"

    fun service(config: HostConfig, engine: JobEngine): SpeechService {
        val library = config.sttLibrary ?: config.root.resolve(DEFAULT_LIBRARY)
        if (Files.isRegularFile(library)) WhisperRuntime.install { System.load(library.toAbsolutePath().toString()) }
        val vad = HostVadSource(config.root.resolve(DEFAULT_VAD_MODEL))
        if (vad.probe() !is SpeechVadState.Ready) System.err.println("Speech VAD is off: ${DEFAULT_VAD_MODEL} is missing (run tools/fetch-stt-vad.py)")
        val holder = SpeechEngineHolder({ WhisperRuntime.loadError }, { config.sttModel?.toString() }, { Files.isRegularFile(java.nio.file.Paths.get(it)) },
            create = whisperSpeechFactory(vad))
        return SpeechService(engine, holder, vad)
    }
}

/** The VAD model file the host fetched; present means on. The file is read in place, so nothing is copied. */
private class HostVadSource(private val file: Path) : SpeechVadSource {
    override fun probe(): SpeechVadState =
        if (Files.isRegularFile(file)) SpeechVadState.Ready(file.toAbsolutePath().toString())
        else SpeechVadState.Missing("The voice-activity model is missing; run tools/fetch-stt-vad.py.")

    override fun resolve(): SpeechVadState = probe()
}
