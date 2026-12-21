package nodellm.gateway

interface ModelRepository {
    fun memory(id: String,context: Int,cache: nodellm.core.KvFormat,streaming: Boolean = false): Any { throw UnsupportedOperationException("Memory preview unavailable") }
    fun kvFormats(id: String, context: Int): Any { throw UnsupportedOperationException("KV format list unavailable") }
    fun estimate(repository: String, revision: String, path: String, context: Int): Any { throw UnsupportedOperationException("Estimate unavailable") }
    fun preset(id: String): nodellm.core.ModelPreset { throw UnsupportedOperationException("Presets unavailable") }
    fun savePreset(id: String, preset: nodellm.core.ModelPreset) { throw UnsupportedOperationException("Presets unavailable") }
    fun library(): Map<String, Any?>
    /** CPU count outside the lowest-clock cluster; the preset editor warns about manual thread counts above it. Null when unknown. */
    fun performanceCores(): Int? = null
    fun removeOrphans(names: Set<String>): Any { throw UnsupportedOperationException("Model cleanup unavailable") }
    fun search(query: String): Any
    fun variants(repository: String): Any
    fun download(repository: String, revision: String, path: String): Any
    /** Downloads a projector file for model [id]; when verified it is associated with that model (master only). */
    fun downloadProjector(id: String, repository: String, revision: String, path: String): Any { throw UnsupportedOperationException("Projectors unavailable") }
    fun linkProjector(id: String, projectorId: String) { throw UnsupportedOperationException("Projectors unavailable") }
    fun unlinkProjector(id: String) { throw UnsupportedOperationException("Projectors unavailable") }
    /** Projector files offered by the repository the model came from, at the model's pinned revision. */
    fun projectorOffers(id: String): Any { throw UnsupportedOperationException("Projectors unavailable") }
    fun pauseDownload(): Any
    fun resumeDownload(): Any
    fun cancelDownload(): Any
    fun load(id: String)
    /** Slider data for [id]: range, default and a preview per context window (master only). */
    fun contextChoice(id: String): Any { throw UnsupportedOperationException("Context choice unavailable") }
    /** Saves [contextSize] as the model's manual context, then loads it; the loader decides RAM or streaming for that window. */
    fun loadWithContext(id: String, contextSize: Int) { throw UnsupportedOperationException("Context choice unavailable") }
    fun unload()
    fun remove(id: String)
    /** Selects the one active speech-to-text model (master only); null clears the selection. Loads nothing. */
    fun selectSpeech(id: String?) { throw UnsupportedOperationException("Speech model selection unavailable") }
    /** Voice (text-to-speech) packages: bundled catalog, installed packages, selection and download state (master only). */
    fun ttsLibrary(): Map<String, Any?> { throw UnsupportedOperationException("Voice models unavailable") }
    /** Starts the resumable, verified download of catalog package [packageId]; the caller has already checked the license acceptance. */
    fun downloadTts(packageId: String): Any { throw UnsupportedOperationException("Voice models unavailable") }
    fun pauseTtsDownload(): Any { throw UnsupportedOperationException("Voice models unavailable") }
    fun resumeTtsDownload(): Any { throw UnsupportedOperationException("Voice models unavailable") }
    fun cancelTtsDownload(): Any { throw UnsupportedOperationException("Voice models unavailable") }
    /** Selects the active voice: [id] is an installed package id (null clears it). A null [voice] or [speed] keeps the stored value of the same package. Loads nothing. */
    fun selectTts(id: String?, voice: Int?, speed: Float?, quality: String? = null) { throw UnsupportedOperationException("Voice models unavailable") }
    fun removeTts(id: String) { throw UnsupportedOperationException("Voice models unavailable") }
}
