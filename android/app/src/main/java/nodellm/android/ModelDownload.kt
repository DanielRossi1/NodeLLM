package nodellm.android

import com.google.gson.Gson
import nodellm.core.ModelRegistry
import nodellm.core.DownloadAutoResume
import nodellm.core.DownloadNetworkPause
import java.io.File
import java.util.UUID

data class ModelDownloadState(val variant: HubVariant? = null, val fileName: String? = null, var state: String = "IDLE",
                              var received: Long = 0, var error: String? = null,
                              /** Consecutive failed attempts in the current streak; the UI shows it while a retry is pending. */
                              var failedAttempts: Int = 0, var notice: String? = null,
                              /** True only when the phone went offline during a transfer; a user pause and an app restart leave it false. */
                              var pausedByNetwork: Boolean = false,
                              /** Library model the master is downloading this projector for; the finished file is associated with it (see [ModelDownload]). */
                              val companionFor: String? = null,
                              /** False after the finished file was discarded as unusable (checksum passed, header unreadable): Resume would only download it again. */
                              var resumable: Boolean = true)

/** The downloaded file matched its checksum but is not a readable model; it was discarded and downloading the same file again cannot help. */
internal class UnusableDownload(message: String, cause: Throwable) : IllegalStateException(message, cause)

/** A download uses the node's foreground service and is resumed only at the master's request. */
class ModelDownload(private val registry: () -> ModelRegistry, private val http: HubHttp, private val changed: () -> Unit,
                    private val maximumBytes: () -> Long, retry: DownloadRetry = DownloadRetry(), private val online: () -> Boolean = { true },
                    /** True while the node service runs: only then does a network pause resume by itself (see [DownloadAutoResume]). */
                    private val autoResumeArmed: () -> Boolean = { false },
                    /** True while a reply is generated: progress journal writes then skip their fsync (see [FsyncCoalescer]). */
                    private val generating: () -> Boolean = { false },
                    /** Run first on the download thread; the Android app lowers its priority behind the decode thread. */
                    private val onWorkerStart: () -> Unit = {},
                    /** Called with the registered file of a projector download; the returned text becomes the download's notice. */
                    private val onCompanion: (nodellm.core.LocalModel, String) -> String? = { _, _ -> null }) {
    private val lock = Any()
    private val fsync = nodellm.core.FsyncCoalescer()
    private val gson = Gson()
    private val journal get() = File(registry().directory, "download.json")
    private var loaded = false
    private var record = ModelDownloadState()
    @Volatile private var stopped = false
    private var worker: Thread? = null
    private val transfer = DownloadTransfer(http, retry, online, { stopped }, ::reportProgress) { DownloadNetworkPause.notice(autoResumeArmed()) }
    private fun restore() {
        if (loaded) return
        if (journal.exists()) try {
            check(journal.length() <= 16_384) { "Download journal exceeds its size limit" }
            record = gson.fromJson(journal.readText(), ModelDownloadState::class.java)
            require(record.state in setOf("IDLE","DOWNLOADING","VERIFYING","PAUSING","PAUSED","CANCELLING","FAILED","COMPLETED")) { "Download journal has an unknown state" }
            record.variant?.let { variant ->
                HubCatalog.repository(variant.repository)
                require(variant.revision.matches(Regex("[a-f0-9]{40}")) && variant.sha256.matches(Regex("[a-f0-9]{64}"))) { "Download journal has an invalid revision or checksum" }
                require(record.fileName?.matches(nodellm.core.ModelFileNames.LIBRARY) == true && variant.bytes > 0 && record.received in 0..variant.bytes) { "Download journal has an invalid file name or size" }
                require(variant.path.length <= 400 && variant.path.split('/').all { it.isNotEmpty() && it !in setOf(".","..") && '\\' !in it }) { "Download journal has an invalid file path" }
            }
            record.companionFor?.let { java.util.UUID.fromString(it) }
            if (record.state == "CANCELLING") { record.fileName?.let { File(registry().directory,"$it.partial").delete() }; record = ModelDownloadState() }
            else if (record.state in setOf("DOWNLOADING", "VERIFYING", "PAUSING")) { record.state = "PAUSED"; record.error = "The download stopped when the app closed. Resume it to continue."; record.notice = null; record.pausedByNetwork = false }
        } catch (_: Exception) { record = ModelDownloadState(state="FAILED", error="Invalid download journal. Cancel the download to reset it.") }
        record.variant?.let { variant -> record.fileName?.let { name ->
            registry().byFile(name)?.takeIf { it.sha256 == variant.sha256 && it.bytes == variant.bytes }?.let { record.state = "COMPLETED"; record.received = variant.bytes; record.error = null }
        } }
        loaded = true
    }
    /** [durable] false skips the fsync: the rename stays atomic, and a progress tick lost in a crash is recomputed from the partial file length. */
    private fun save(durable: Boolean = true) {
        val directory = registry().directory; check(directory.isDirectory || directory.mkdirs()) { "Could not create the model folder" }
        val bytes = gson.toJson(record).toByteArray(); require(bytes.size <= 16_384) { "Download metadata exceed the limit" }
        nodellm.core.AtomicWrite.write(journal, bytes, "Could not save download progress", File(directory, "download.partial"), durable)
    }
    /** Called by the transfer for each progress tick, attempt start and retry notice; a notice also refreshes the UI. */
    private fun reportProgress(received: Long, failures: Int, notice: String?) {
        synchronized(lock) { record.received = received; record.failedAttempts = failures; record.notice = notice; save(durable = notice != null || fsync.due(System.currentTimeMillis(), generating())) }
        if (notice != null) changed()
    }
    fun view(): ModelDownloadState = synchronized(lock) { restore(); record.copy() }
    fun start(variant: HubVariant, companionFor: String? = null): ModelDownloadState = synchronized(lock) {
        restore(); check(worker?.isAlive != true && record.state !in setOf("DOWNLOADING", "VERIFYING", "PAUSED", "FAILED")) { "Finish or cancel the previous download first" }
        require(variant.bytes in 1..maximumBytes()) { nodellm.core.ModelSizeLimit.exceeded(maximumBytes(), variant.bytes) }
        val extension = nodellm.core.ModelFileNames.extensionFor(variant.path) ?: throw IllegalArgumentException("Only GGUF and whisper.cpp model files can be downloaded")
        record = ModelDownloadState(variant, "model-${UUID.randomUUID()}.$extension", companionFor = companionFor); launch(); record.copy()
    }
    /** Called when a validated network is back: resumes only a download that network loss paused (see [DownloadAutoResume]). */
    fun networkRestored(serviceRunning: Boolean): Boolean = synchronized(lock) {
        restore()
        if (!DownloadAutoResume.shouldResume(record.state, record.pausedByNetwork, record.variant != null, serviceRunning,
                worker?.isAlive == true, online())) return@synchronized false
        launch(); true
    }
    fun resume(): ModelDownloadState = synchronized(lock) {
        restore(); check(worker?.isAlive != true && record.variant != null && record.state in setOf("PAUSED", "FAILED")) { "No download to resume" }
        check(record.resumable) { "The downloaded file was discarded because it is not a readable model. Cancel the download and choose another file or revision." }
        launch(); record.copy()
    }
    fun pause(): ModelDownloadState = synchronized(lock) { restore(); stopped = true; record.pausedByNetwork = false; if (worker?.isAlive == true) { record.state = "PAUSING"; save() }; record.copy() }
    fun cancel(): ModelDownloadState = synchronized(lock) {
        restore(); stopped = true
        if (worker?.isAlive == true) { record.state = "CANCELLING"; save() }
        else if (record.state != "COMPLETED") { record.fileName?.let { File(registry().directory, "$it.partial").delete() }; record = ModelDownloadState(); save() }
        record.copy()
    }
    private fun launch() {
        val variant = record.variant!!; require(variant.bytes in 1..maximumBytes()) { nodellm.core.ModelSizeLimit.exceeded(maximumBytes(), variant.bytes) }; val partial = File(registry().directory, "${record.fileName}.partial")
        check(registry().directory.isDirectory || registry().directory.mkdirs()) { "Could not create the model folder" }
        if (partial.length() > variant.bytes)
            check(partial.delete()) { "The partial file exceeds the expected size and could not be discarded. Check free storage." }
        val usable = registry().directory.usableSpace
        check(!DownloadMessages.storageShort(variant.bytes - partial.length(), usable)) { DownloadMessages.notEnoughStorage(variant.bytes - partial.length(), usable) }
        stopped = false; record.state = "DOWNLOADING"; record.error = null; record.received = partial.length(); record.failedAttempts = 0; record.notice = null; record.pausedByNetwork = false
        try { save() } catch (error: Exception) { record.state = "FAILED"; record.error = "Progress was not saved: check free storage."; throw error }
        worker = Thread({ onWorkerStart(); perform(variant, partial) }, "nodellm-model-download").apply { start() }
        changed()
    }
    private fun perform(variant: HubVariant, partial: File) {
        try {
            if (partial.length() < variant.bytes) transfer.fetch(variant, partial)
            check(!stopped) { "Download paused" }
            synchronized(lock) { record.state = "VERIFYING"; record.received = partial.length(); record.notice = null; save() }; changed()
            check(partial.length() == variant.bytes) { "Invalid download size" }
            val hash = ModelRegistry.digest(partial)
            check(!stopped) { "Download paused" }
            if (hash != variant.sha256) { partial.delete(); error("Invalid checksum: the file was discarded") }
            // The bytes are what the publisher declared, yet the header is unreadable: keeping the full partial would make every Resume hash it again.
            try { nodellm.core.ModelDescriptor.describe(partial, variant.path) } catch (error: Exception) {
                partial.delete()
                throw UnusableDownload("Checksum passed but the model header is unreadable (${error.message?.take(60) ?: error::class.java.simpleName}). " +
                    "File discarded; cancel and choose another file.", error)
            }
            val final = File(registry().directory, record.fileName!!)
            synchronized(lock) {
                check(!stopped) { "Download paused" }
                check(partial.renameTo(final)) { "Could not complete the download" }
                val entry = try { registry().register(final, variant.path.substringAfterLast('/'), hash, variant.repository, variant.revision, variant.path, variant.license) }
                catch (error: Exception) { final.renameTo(partial); throw error }
                record.state = "COMPLETED"; record.notice = record.companionFor?.let { onCompanion(entry, it) }; save(); worker = null
            }
        } catch (error: Exception) {
            synchronized(lock) {
                if (record.state == "COMPLETED") record.error = "Model verified; progress was not saved. Check free storage."
                else if (record.state == "CANCELLING") { partial.delete(); record = ModelDownloadState() }
                // A pause requested by the user while the transfer was failing stays a user pause: it is never resumed by the network.
                else if (error is DownloadNetworkPause && !stopped) { record.state = "PAUSED"; record.received = partial.length(); record.notice = DownloadNetworkPause.notice(autoResumeArmed()); record.error = null; record.pausedByNetwork = true }
                else { if (error is UnusableDownload) record.resumable = false
                    record.state = if (stopped) "PAUSED" else "FAILED"; record.received = partial.length(); record.notice = null; record.error = if (stopped) null else DownloadMessages.failure(error, variant.bytes - partial.length(), runCatching { registry().directory.usableSpace }.getOrNull(), record.failedAttempts) } // a pause is not an error
                runCatching { save() }.onFailure { record.error = "Progress was not saved: check free storage and retry." }
                worker = null
            }
        } finally { changed() }
    }
}
