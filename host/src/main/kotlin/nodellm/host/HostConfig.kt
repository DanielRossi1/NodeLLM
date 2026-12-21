package nodellm.host

import java.nio.file.Path
import java.nio.file.Paths

/** [sttModel] and [sttLibrary] enable speech-to-text on the host (HostSpeech). [fixtureModel] is the test-only `--fixture-model tools` option: one tool-capable model is advertised, nothing is inferred. */
data class HostConfig(val root: Path, val port: Int, val bind: String, val fixtureModel: Boolean = false,
                      val sttModel: Path? = null, val sttLibrary: Path? = null,
                      /** Folder holding the files of a voice package (see [HostTts]) and the voice library; they enable text-to-speech on the host. */
                      val ttsModel: Path? = null, val ttsLibrary: Path? = null) {
    companion object {
        fun parse(arguments: Array<String>): HostConfig {
            require(arguments.size % 2 == 0) { "Options require values" }
            val values = arguments.toList().chunked(2).associate { it[0] to it[1] }
            require(values.keys.all { it in setOf("--root", "--port", "--bind", "--fixture-model", "--stt-model", "--stt-library", "--tts-model", "--tts-library") })
            val fixture = values["--fixture-model"]?.also { require(it == "tools") { "Unknown fixture model: $it" } } != null
            val root = Paths.get(values["--root"] ?: ".").toAbsolutePath().normalize()
            val port = (values["--port"] ?: "0").toInt()
            require(port in 0..65535)
            return HostConfig(root, port, values["--bind"] ?: "127.0.0.1", fixture,
                values["--stt-model"]?.let { Paths.get(it).toAbsolutePath().normalize() }, values["--stt-library"]?.let { Paths.get(it).toAbsolutePath().normalize() },
                values["--tts-model"]?.let { Paths.get(it).toAbsolutePath().normalize() }, values["--tts-library"]?.let { Paths.get(it).toAbsolutePath().normalize() })
        }
    }
}
