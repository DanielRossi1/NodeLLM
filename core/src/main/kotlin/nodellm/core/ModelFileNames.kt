package nodellm.core

/** Names of the weight files the node keeps: GGUF (text, image, projector) and whisper.cpp ggml `.bin` (speech). */
object ModelFileNames {
    /** A registered library file: the node's own name, never a caller-supplied one. */
    val LIBRARY = Regex("model-[a-f0-9-]+\\.(gguf|bin)")

    /** Whisper.cpp ggml model files are `.bin`; the header magic is validated when they are read. */
    fun isSpeechFile(name: String): Boolean = name.endsWith(".bin", ignoreCase = true)

    /** Extension a library file takes for a remote [path] (gguf or bin), or null when the path names another kind of file. */
    fun extensionFor(path: String): String? = when {
        path.endsWith(".gguf", ignoreCase = true) -> "gguf"
        isSpeechFile(path) -> "bin"
        else -> null
    }

    /** Whisper.cpp file naming in the official repository (ggml-tiny.bin, ggml-base.en-q5_0.bin, ggml-large-v3-turbo.bin ...). */
    fun isWhisperName(name: String): Boolean = Regex("ggml-[A-Za-z0-9._-]+\\.bin", RegexOption.IGNORE_CASE).matches(name)
}
