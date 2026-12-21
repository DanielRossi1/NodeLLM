package nodellm.host

import nodellm.core.TtsCatalog
import nodellm.core.TtsPackageManifest
import nodellm.gateway.ActiveTtsModel
import nodellm.gateway.ActiveTtsModelRef
import nodellm.gateway.JobEngine
import nodellm.gateway.SherpaRuntime
import nodellm.gateway.TtsEngineHolder
import nodellm.gateway.TtsService
import nodellm.gateway.sherpaSpeechFactory
import java.io.File
import java.nio.file.Files
import java.nio.file.Path

/**
 * Text-to-speech on the development host: the native library from `--tts-library` (default `build/speech-onnx/host`, see
 * tools/build-speech-onnx.sh host) and the voice package folder from `--tts-model` (the files of [TtsCatalog.SUPERTONIC_3_INT8] by name).
 * Without them text-to-speech reports "no voice model"; nothing is downloaded.
 */
object HostTts {
    const val DEFAULT_LIBRARY = "build/speech-onnx/host/libnodellm-speech.so"

    fun service(config: HostConfig, engine: JobEngine): TtsService {
        val library = config.ttsLibrary ?: config.root.resolve(DEFAULT_LIBRARY)
        if (Files.isRegularFile(library)) SherpaRuntime.install { System.load(library.toAbsolutePath().toString()) }
        val holder = TtsEngineHolder({ SherpaRuntime.loadError }, HostActiveVoice(config.ttsModel), sherpaSpeechFactory())
        return TtsService(engine, holder, diagnose = { System.err.println("NodeLLM tts: $it") })
    }
}

/** The voice package folder given on the command line, accepted only when every file of the catalog package is there at its size. */
internal class HostActiveVoice(private val folder: Path?, private val manifest: TtsPackageManifest = TtsCatalog.SUPERTONIC_3_INT8) : ActiveTtsModel {
    override fun current(): ActiveTtsModelRef? {
        val directory = folder?.toFile() ?: return null
        if (!manifest.files.all { File(directory, it.name).let { file -> file.isFile && file.length() == it.bytes } }) return null
        return ActiveTtsModelRef("host-voice", manifest, directory.absolutePath, manifest.defaultVoiceId, 1.0f)
    }
}
