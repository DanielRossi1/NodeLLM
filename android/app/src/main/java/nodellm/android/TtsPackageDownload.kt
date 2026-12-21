package nodellm.android

import com.google.gson.Gson
import nodellm.core.AtomicWrite
import nodellm.core.DownloadAutoResume
import nodellm.core.DownloadNetworkPause
import nodellm.core.FsyncCoalescer
import nodellm.core.InstalledTtsPackage
import nodellm.core.ModelRegistry
import nodellm.core.TtsCatalog
import nodellm.core.TtsPackageFile
import nodellm.core.TtsPackageManifest
import nodellm.core.TtsPackageStore
import java.io.File

/** Download progress of a voice package, journaled as `tts-download.json`. [received] counts bytes of the whole package. */
data class TtsDownloadState(val packageId: String? = null, val installId: String? = null, var state: String = "IDLE", var file: String? = null,
                            var received: Long = 0, var total: Long = 0, var error: String? = null, var failedAttempts: Int = 0,
                            var notice: String? = null, var pausedByNetwork: Boolean = false)

/**
 * Resumable, verified download of a multi-file voice package into a partial folder ([TtsPackageStore]). Every file is fetched with the
 * same transfer as model weights ([DownloadTransfer]: resume from the partial length, retry with back-off, pause when offline), checked
 * for size and SHA-256 and only then renamed to its final name, so a restart resumes at the first unfinished file. The package becomes
 * visible by one atomic folder rename after the last file ([TtsPackageStore.commit]); a partial package is never selectable.
 */
class TtsPackageDownload(private val directory: () -> File, private val store: () -> TtsPackageStore, http: HubHttp, private val changed: () -> Unit,
                         retry: DownloadRetry = DownloadRetry(), private val online: () -> Boolean = { true },
                         private val autoResumeArmed: () -> Boolean = { false }, private val generating: () -> Boolean = { false },
                         private val onWorkerStart: () -> Unit = {},
                         private val catalog: (String) -> TtsPackageManifest? = TtsCatalog::find) {
    private val lock = Any()
    private val gson = Gson()
    private val fsync = FsyncCoalescer()
    private val journal get() = File(directory(), JOURNAL)
    private var loaded = false
    private var record = TtsDownloadState()
    @Volatile private var stopped = false
    private var worker: Thread? = null
    /** Bytes of the files already complete: written by the worker under [lock] and read under it by progress reports and the status view. */
    @Volatile private var finishedBytes = 0L
    private val transfer = DownloadTransfer(http, retry, online, { stopped }, ::reportProgress) { DownloadNetworkPause.notice(autoResumeArmed()) }

    private fun restore() {
        if (loaded) return
        if (journal.exists()) try {
            check(journal.length() <= 8_192) { "Download journal exceeds its size limit" }
            record = gson.fromJson(journal.readText(), TtsDownloadState::class.java)
            require(record.state in setOf("IDLE", "DOWNLOADING", "VERIFYING", "PAUSING", "PAUSED", "CANCELLING", "FAILED", "COMPLETED")) { "Unknown state" }
            record.packageId?.let { require(catalog(it) != null) { "Unknown voice package" } }
            record.installId?.let { require(TtsPackageStore.ID.matches(it)) { "Invalid install id" } }
            if (record.state == "CANCELLING") { record.installId?.let { store().partialDirectory(it).deleteRecursively() }; record = TtsDownloadState() }
            else if (record.state in setOf("DOWNLOADING", "VERIFYING", "PAUSING")) {
                record.state = "PAUSED"; record.error = "The download stopped when the app closed. Resume it to continue."; record.notice = null; record.pausedByNetwork = false
            }
        } catch (_: Exception) { record = TtsDownloadState(state = "FAILED", error = "Invalid download journal. Cancel the download to reset it.") }
        record.packageId?.let { id -> record.installId?.let { if (store().get(it) != null) { record.state = "COMPLETED"; record.error = null; record.received = catalog(id)?.bytes ?: record.received } } }
        store().recover(keep = record.installId.takeIf { record.state in setOf("PAUSED", "FAILED") })
        loaded = true
    }

    private fun save(durable: Boolean = true) {
        val folder = directory(); check(folder.isDirectory || folder.mkdirs()) { "Could not create the model folder" }
        val bytes = gson.toJson(record).toByteArray(); require(bytes.size <= 8_192) { "Download metadata exceed the limit" }
        AtomicWrite.write(journal, bytes, "Could not save download progress", File(folder, "tts-download.partial"), durable)
    }

    private fun reportProgress(received: Long, failures: Int, notice: String?) {
        synchronized(lock) { record.received = finishedBytes + received; record.failedAttempts = failures; record.notice = notice
            save(durable = notice != null || fsync.due(System.currentTimeMillis(), generating())) }
        if (notice != null) changed()
    }

    fun view(): TtsDownloadState = synchronized(lock) { restore(); record.copy() }

    /** Starts downloading catalog package [packageId]. Refused while another download is unfinished or when it is already installed. */
    fun start(packageId: String): TtsDownloadState = synchronized(lock) {
        restore()
        val manifest = catalog(packageId) ?: throw IllegalArgumentException("Unknown voice package")
        check(worker?.isAlive != true && record.state !in setOf("DOWNLOADING", "VERIFYING", "PAUSED", "FAILED")) { "Finish or cancel the previous download first" }
        check(store().installed(packageId) == null) { "This voice model is already installed" }
        record = TtsDownloadState(packageId, store().begin(), total = manifest.bytes); launch(manifest); record.copy()
    }

    fun networkRestored(serviceRunning: Boolean): Boolean = synchronized(lock) {
        restore()
        val manifest = record.packageId?.let(catalog) ?: return@synchronized false
        if (!DownloadAutoResume.shouldResume(record.state, record.pausedByNetwork, true, serviceRunning, worker?.isAlive == true, online())) return@synchronized false
        launch(manifest); true
    }

    fun resume(): TtsDownloadState = synchronized(lock) {
        restore()
        val manifest = record.packageId?.let(catalog)
        check(worker?.isAlive != true && manifest != null && record.state in setOf("PAUSED", "FAILED")) { "No download to resume" }
        launch(manifest); record.copy()
    }

    fun pause(): TtsDownloadState = synchronized(lock) { restore(); stopped = true; record.pausedByNetwork = false; if (worker?.isAlive == true) { record.state = "PAUSING"; save() }; record.copy() }

    fun cancel(): TtsDownloadState = synchronized(lock) {
        restore(); stopped = true
        if (worker?.isAlive == true) { record.state = "CANCELLING"; save() }
        else if (record.state != "COMPLETED") { record.installId?.let { store().partialDirectory(it).deleteRecursively() }; record = TtsDownloadState(); save() }
        record.copy()
    }

    private fun launch(manifest: TtsPackageManifest) {
        val folder = store().partialDirectory(record.installId!!)
        check(folder.isDirectory || folder.mkdirs()) { "Could not create the voice folder" }
        val have = manifest.files.sumOf { file -> File(folder, file.name).takeIf { it.isFile && it.length() == file.bytes }?.length() ?: File(folder, "${file.name}.part").takeIf { it.isFile }?.length() ?: 0L }
        val usable = directory().usableSpace
        check(!DownloadMessages.storageShort(manifest.bytes - have, usable)) { DownloadMessages.notEnoughStorage(manifest.bytes - have, usable) }
        stopped = false; record.state = "DOWNLOADING"; record.error = null; record.received = have; record.total = manifest.bytes; record.failedAttempts = 0; record.notice = null; record.pausedByNetwork = false
        try { save() } catch (error: Exception) { record.state = "FAILED"; record.error = "Progress was not saved: check free storage."; throw error }
        worker = Thread({ onWorkerStart(); perform(manifest, folder) }, "nodellm-voice-download").apply { start() }
        changed()
    }

    private fun perform(manifest: TtsPackageManifest, folder: File) {
        try {
            synchronized(lock) { finishedBytes = 0 }
            for (file in manifest.files) {
                check(!stopped) { "Download paused" }
                val final = File(folder, file.name)
                if (final.isFile && final.length() == file.bytes) { synchronized(lock) { finishedBytes += file.bytes }; continue }
                synchronized(lock) { record.file = file.name; record.received = finishedBytes; save() }
                val partial = File(folder, "${file.name}.part")
                if (partial.length() > file.bytes) check(partial.delete()) { "A partial voice file could not be discarded. Check free storage." }
                val variant = HubVariant(manifest.repository, manifest.revision, file.path, file.bytes, file.sha256, null)
                if (partial.length() < file.bytes) transfer.fetch(variant, partial)
                check(!stopped) { "Download paused" }
                synchronized(lock) { if (record.state == "DOWNLOADING") record.state = "VERIFYING"; record.received = finishedBytes + partial.length(); record.notice = null; save() }; changed() // a pause or cancel that arrived keeps its own state
                check(partial.length() == file.bytes) { "Invalid download size" }
                if (ModelRegistry.digest(partial) != file.sha256) { partial.delete(); error("Invalid checksum for ${file.name}: the file was discarded") }
                check(!stopped) { "Download paused" }
                check(partial.renameTo(final)) { "Could not complete the download" }
                synchronized(lock) { finishedBytes += file.bytes }
                synchronized(lock) { if (record.state == "VERIFYING") record.state = "DOWNLOADING"; record.received = finishedBytes; save() }
            }
            synchronized(lock) {
                check(!stopped) { "Download paused" }
                store().commit(record.installId!!, manifest)
                record.state = "COMPLETED"; record.file = null; record.received = manifest.bytes; record.notice = null; save(); worker = null
            }
        } catch (error: Exception) {
            synchronized(lock) {
                val remaining = manifest.bytes - finishedBytes
                if (record.state == "COMPLETED") record.error = "Voice model verified; progress was not saved. Check free storage."
                else if (record.state == "CANCELLING") { store().partialDirectory(record.installId!!).deleteRecursively(); record = TtsDownloadState() }
                else if (error is DownloadNetworkPause && !stopped) { record.state = "PAUSED"; record.notice = DownloadNetworkPause.notice(autoResumeArmed()); record.error = null; record.pausedByNetwork = true }
                else { record.state = if (stopped) "PAUSED" else "FAILED"; record.notice = null; record.error = if (stopped) null else DownloadMessages.failure(error, remaining, runCatching { directory().usableSpace }.getOrNull(), record.failedAttempts) }
                runCatching { save() }.onFailure { record.error = "Progress was not saved: check free storage and retry." }
                worker = null
            }
        } finally { changed() }
    }

    /** The installed package of the current record, if it completed. */
    fun installed(): InstalledTtsPackage? = synchronized(lock) { restore(); record.installId?.let { store().get(it) } }

    companion object { const val JOURNAL = "tts-download.json" }
}
