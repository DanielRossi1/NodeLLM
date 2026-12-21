package nodellm.android

import nodellm.core.InstalledTtsPackage
import nodellm.core.TtsMemory
import nodellm.core.TtsCatalog
import nodellm.core.TtsModelSelection
import nodellm.core.TtsPackageManifest
import nodellm.core.TtsQuality
import nodellm.core.TtsSelection
import nodellm.gateway.ActiveTtsModel
import nodellm.gateway.StoreActiveTtsModel
import nodellm.gateway.TTS_IDLE_UNLOAD_MILLIS
import nodellm.gateway.fileRecordStore
import java.io.File

/**
 * The master's voice (text-to-speech) models: the bundled catalog, the packages installed in [directory], the one selected and the
 * download in progress. [status] is the engine status view (available, code, reason). Everything the Models page needs is [library].
 */
class VoiceModels(private val directory: File, http: HubHttp, changed: () -> Unit, online: () -> Boolean = { true },
                  autoResumeArmed: () -> Boolean = { false }, generating: () -> Boolean = { false }, onWorkerStart: () -> Unit = {},
                  private val status: () -> Map<String, Any?> = { emptyMap() },
                  private val catalog: List<TtsPackageManifest> = TtsCatalog.packages) {
    val store = fileTtsPackageStore(directory) { id -> catalog.firstOrNull { it.id == id } }
    fun selection() = TtsModelSelection(fileRecordStore(directory))
    val active: ActiveTtsModel = StoreActiveTtsModel({ store }, ::selection)
    val download = TtsPackageDownload({ directory }, { store }, http, changed, DownloadRetry(), online, autoResumeArmed, generating, onWorkerStart,
        { id -> catalog.firstOrNull { it.id == id } })

    /** The `tts` object of the model library payload (contract in docs/api.md). */
    fun library(): Map<String, Any?> {
        val installed = store.list().associateBy { it.manifest.id }
        val chosen = selection().current()?.takeIf { store.get(it.id) != null }
        val state = download.view()
        return mapOf(
            "packages" to catalog.map { view(it, installed[it.id], chosen) },
            "idleUnloadSeconds" to TTS_IDLE_UNLOAD_MILLIS / 1000,
            "active" to chosen?.let { mapOf("id" to it.id, "voice" to it.voice, "speed" to it.speed, "quality" to it.quality) },
            "download" to mapOf("state" to state.state, "package" to state.packageId, "file" to state.file, "received" to state.received, "total" to state.total,
                "error" to state.error, "notice" to state.notice, "failedAttempts" to state.failedAttempts),
            "status" to status())
    }

    private fun view(manifest: TtsPackageManifest, installed: InstalledTtsPackage?, chosen: TtsSelection?): Map<String, Any?> = mapOf(
        "id" to manifest.id, "name" to manifest.name, "family" to manifest.family, "languages" to manifest.languages,
        "defaultLanguage" to manifest.defaultLanguage, "sampleRate" to manifest.sampleRate, "bytes" to manifest.bytes,
        "voices" to manifest.voices.map { mapOf("id" to it.id, "name" to it.name) }, "defaultVoice" to manifest.defaultVoiceId,
        "license" to mapOf("id" to manifest.license.id, "name" to manifest.license.name, "notice" to manifest.license.notice),
        "syntheticNotice" to manifest.syntheticNotice,
        "memory" to TtsMemory.figure(manifest.bytes, null).let { mapOf("bytes" to it.bytes, "basis" to it.basis) },
        "installed" to installed?.let { mapOf("id" to it.id, "bytes" to it.manifest.bytes, "createdAt" to it.createdAt) },
        "active" to (installed != null && installed.id == chosen?.id))

    /**
     * The `voiceModel` object of the status payload: the selected package, whether its engine is resident ([loaded], from the holder),
     * and its RAM figure. Ids and names only; no file paths.
     */
    fun memoryStatus(loaded: Boolean): Map<String, Any?> {
        val chosen = active.current()
        return TtsMemory.status(chosen?.id, chosen?.displayName, chosen?.manifest?.bytes, loaded, TTS_IDLE_UNLOAD_MILLIS / 1000)
    }

    /** Selects [id] (an installed package) or clears the selection; a null [voice], [speed] or [quality] keeps the stored value of the same package. */
    fun select(id: String?, voice: Int?, speed: Float?, quality: String? = null) {
        if (id == null) { selection().select(null); return }
        val installed = store.get(id) ?: throw IllegalArgumentException("Voice model is not installed")
        require(voice == null || installed.manifest.voices.any { it.id == voice }) { "Unknown voice" }
        val current = selection().current()?.takeIf { it.id == id }
        selection().select(TtsSelection(id, voice ?: current?.voice ?: installed.manifest.defaultVoiceId, speed ?: current?.speed ?: TtsModelSelection.DEFAULT_SPEED,
            quality ?: current?.quality ?: TtsQuality.DEFAULT))
    }

    /** Removes an installed package (and the selection when it pointed at it). Refused while a download writes into the store. */
    fun remove(id: String) {
        check(download.view().state !in setOf("DOWNLOADING", "VERIFYING", "PAUSING", "CANCELLING")) { "Wait for the download to finish or pause it first" }
        if (selection().current()?.id == id) selection().select(null)
        store.remove(id)
    }
}
