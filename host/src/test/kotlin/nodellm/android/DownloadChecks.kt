package nodellm.android

import nodellm.core.ModelRegistry
import java.io.File
import java.net.URI
import java.util.concurrent.CountDownLatch
import javax.net.ssl.HttpsURLConnection

private class FixtureConnection(private val data: ByteArray, private val offset: Int, private val range: String?,
                                private val gate: CountDownLatch? = null) : HttpsURLConnection(URI("https://huggingface.co/fixture").toURL()) {
    override fun connect() = Unit
    override fun disconnect() = Unit
    override fun usingProxy() = false
    override fun getCipherSuite() = "fixture"
    override fun getLocalCertificates(): Array<java.security.cert.Certificate>? = null
    override fun getServerCertificates(): Array<java.security.cert.Certificate> = emptyArray()
    override fun getResponseCode() = if (offset > 0) 206 else 200
    override fun getHeaderField(name: String) = if (name == "Content-Range") range else null
    override fun getInputStream() = object : java.io.ByteArrayInputStream(data,offset,data.size-offset) {
        override fun read(buffer: ByteArray, off: Int, len: Int): Int { gate?.await(); return super.read(buffer,off,len) }
    }
}

/** A connection that yields a single byte per attempt before EOF, with a valid resume range each time. */
private class TrickleConnection(private val data: ByteArray, private val offset: Int) : HttpsURLConnection(URI("https://huggingface.co/fixture").toURL()) {
    override fun connect() = Unit
    override fun disconnect() = Unit
    override fun usingProxy() = false
    override fun getCipherSuite() = "fixture"
    override fun getLocalCertificates(): Array<java.security.cert.Certificate>? = null
    override fun getServerCertificates(): Array<java.security.cert.Certificate> = emptyArray()
    override fun getResponseCode() = if (offset > 0) 206 else 200
    override fun getHeaderField(name: String) = if (name == "Content-Range") "bytes $offset-${data.size - 1}/${data.size}" else null
    override fun getInputStream() = java.io.ByteArrayInputStream(data, offset, minOf(1, data.size - offset))
}

fun main() {
    headerChecks()
    val root = File("build/download-tests").apply { deleteRecursively(); mkdirs() }
    val fast = DownloadRetry(baseDelayMillis = 0, maxDelayMillis = 0)
    val data = java.nio.ByteBuffer.allocate(24 + 800_000).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        .putInt(0x46554747).putInt(3).putLong(0).putLong(0).array()
    val fixture = File(root,"fixture.gguf").apply { writeBytes(data) }
    val sha = ModelRegistry.digest(fixture)
    val variant = HubVariant("fixture/model","a".repeat(40),"fixture.gguf",data.size.toLong(),sha,"MIT")
    fun await(check: () -> Boolean) { val deadline = System.nanoTime() + 5_000_000_000; while (!check()) { check(System.nanoTime() < deadline) { "Download fixture timeout" }; Thread.sleep(5) } }
    val offsets = mutableListOf<Long>()
    var gate: CountDownLatch? = null
    var invalidRange = false
    val http = object : HubHttp() {
        override fun open(address: String, range: Long?, end: Long?): HttpsURLConnection {
            val offset = range ?: 0; synchronized(offsets) { offsets.add(offset) }
            return FixtureConnection(data,offset.toInt(),if (invalidRange) "bytes 0-1/2" else "bytes $offset-${data.size-1}/${data.size}",gate)
        }
    }
    val registry = ModelRegistry(File(root,"library"))
    val download = ModelDownload({registry},http,{}, { 2_000_000 }, fast)
    gate = CountDownLatch(1)
    download.start(variant); await { offsets.isNotEmpty() }; download.pause(); gate!!.countDown()
    await { download.view().state == "PAUSED" }; check(download.view().error == null) { "a pause is not an error: ${download.view().error}" }
    val state = download.view(); val partial = File(registry.directory,"${state.fileName}.partial")
    partial.writeBytes(data.copyOfRange(0,262_144))
    gate = null
    val restored = ModelDownload({registry},http,{}, { 2_000_000 }, fast)
    check(restored.view().state == "PAUSED"); restored.resume()
    await { restored.view().state == "COMPLETED" }
    check(offsets.last() == 262_144L && registry.list().single().sha256 == sha)
    check(registry.file(registry.list().single().id).readBytes().contentEquals(data))
    restored.cancel(); check(restored.view().state == "COMPLETED") { "cancel after completion keeps the completed record" }
    val corrupt = ModelDownload({ModelRegistry(File(root,"corrupt"))},http,{}, { 2_000_000 }, fast)
    corrupt.start(variant.copy(sha256="0".repeat(64))); await { corrupt.view().state == "FAILED" }
    check(!File(root,"corrupt/${corrupt.view().fileName}.partial").exists())
    check(runCatching { corrupt.start(variant) }.isFailure) // Failed transfer must be cancelled before replacing its journal.
    check(ModelRegistry(File(root,"corrupt")).list().isEmpty()); corrupt.cancel(); check(corrupt.view().state == "IDLE")
    val invalid = ModelDownload({ModelRegistry(File(root,"invalid"))},http,{}, { 2_000_000 }, fast)
    gate = CountDownLatch(1); invalid.start(variant); await { offsets.size >= 4 }; invalid.pause(); gate!!.countDown()
    await { invalid.view().state == "PAUSED" }; File(root,"invalid/${invalid.view().fileName}.partial").writeBytes(data.copyOfRange(0,100))
    // An unconfirmed 206 range discards the partial file and restarts from zero instead of failing the download.
    gate = null; invalidRange = true; invalid.resume(); await { invalid.view().state == "COMPLETED" }
    check(offsets.last() == 0L && invalid.view().error == null) { "unconfirmed Range must restart from zero" }
    check(runCatching { ModelDownload({registry},http,{}, { 100 }, fast).start(variant) }.isFailure)
    val brokenRoot = File(root,"broken").apply { mkdirs() }; File(brokenRoot,"download.json").writeText("invalid json")
    val broken = ModelDownload({ModelRegistry(brokenRoot)},http,{}, { 2_000_000 }, fast)
    check(broken.view().state == "FAILED" && ModelRegistry(brokenRoot).list().isEmpty()); broken.cancel(); check(broken.view().state == "IDLE")
    val storageRoot = File(root,"storage-error")
    val storage = ModelDownload({ModelRegistry(storageRoot)},http,{}, { 2_000_000 }, fast)
    invalidRange = false; gate = CountDownLatch(1); storage.start(variant)
    File(storageRoot,"download.json").let { check(it.delete() && it.mkdir()) }; gate!!.countDown()
    await { storage.view().state == "FAILED" }; check(storage.view().error!!.contains("not saved"))
    check(runCatching { HubCatalog.repository("../../etc") }.isFailure)
    // A terminal notification must permit an immediate resume, even before its thread returns.
    val resumeTriggered = java.util.concurrent.atomic.AtomicBoolean(false)
    val resumeSucceeded = java.util.concurrent.atomic.AtomicBoolean(false)
    lateinit var immediate: ModelDownload
    gate = CountDownLatch(1)
    immediate = ModelDownload({ModelRegistry(File(root,"immediate"))},http,{
        if (immediate.view().state == "PAUSED" && resumeTriggered.compareAndSet(false,true))
            resumeSucceeded.set(runCatching { immediate.resume() }.isSuccess)
    }, { 2_000_000 }, fast)
    immediate.start(variant); immediate.pause(); gate!!.countDown()
    await { resumeSucceeded.get() }
    await { immediate.view().state == "COMPLETED" }
    val overlongRegistry = ModelRegistry(File(root,"overlong"))
    val overlong = ModelDownload({overlongRegistry},http,{}, { 2_000_000 }, fast)
    gate = CountDownLatch(1); overlong.start(variant); overlong.pause(); gate!!.countDown()
    await { overlong.view().state == "PAUSED" }
    File(overlongRegistry.directory,"${overlong.view().fileName}.partial").writeBytes(data+ByteArray(20))
    gate = null; overlong.resume(); await { overlong.view().state == "COMPLETED" }
    check(offsets.last() == 0L && overlongRegistry.list().single().sha256 == sha)
    // A file that passes its checksum but has no readable model header is discarded (never kept as a full partial that Resume would hash again)
    // and the failure is not resumable, with an actionable message.
    val garbage = ByteArray(4096) { (it % 251).toByte() }
    val garbageVariant = HubVariant("fixture/model", "c".repeat(40), "garbage.gguf", garbage.size.toLong(), ModelRegistry.digest(File(root, "garbage.gguf").apply { writeBytes(garbage) }), "MIT")
    val garbageHttp = object : HubHttp() { override fun open(address: String, range: Long?, end: Long?): HttpsURLConnection { val offset = (range ?: 0).toInt(); return FixtureConnection(garbage, offset, "bytes $offset-${garbage.size - 1}/${garbage.size}") } }
    val garbageRegistry = ModelRegistry(File(root, "garbage"))
    val unreadable = ModelDownload({ garbageRegistry }, garbageHttp, {}, { 2_000_000 }, fast)
    unreadable.start(garbageVariant); await { unreadable.view().state == "FAILED" }
    val unreadableView = unreadable.view()
    check(!File(garbageRegistry.directory, "${unreadableView.fileName}.partial").exists()) { "an unreadable finished file must not stay as a partial" }
    check(!unreadableView.resumable && unreadableView.error!!.contains("discarded") && unreadableView.error!!.contains("cancel")) { "actionable, non-resumable: $unreadableView" }
    check(runCatching { unreadable.resume() }.exceptionOrNull()?.message?.contains("Cancel") == true) { "Resume of a discarded file is refused" }
    check(garbageRegistry.list().isEmpty()); unreadable.cancel(); check(unreadable.view().state == "IDLE" && unreadable.view().resumable)
    // A trickle of one byte per attempt must fail closed quickly instead of looping forever.
    val trickleData = ByteArray(1000)
    val trickleOffsets = mutableListOf<Long>()
    val trickleHttp = object : HubHttp() {
        override fun open(address: String, range: Long?, end: Long?): HttpsURLConnection {
            val offset = (range ?: 0).toInt(); synchronized(trickleOffsets) { trickleOffsets.add(offset.toLong()) }
            return TrickleConnection(trickleData, offset)
        }
    }
    val trickleRegistry = ModelRegistry(File(root, "trickle"))
    val trickle = ModelDownload({ trickleRegistry }, trickleHttp, {}, { 2_000_000 }, fast)
    trickle.start(HubVariant("fixture/model", "b".repeat(40), "trickle.gguf", 1000L, "0".repeat(64), "MIT"))
    await { trickle.view().state == "FAILED" }
    val tricklePartial = File(trickleRegistry.directory, "${trickle.view().fileName}.partial")
    check(trickleOffsets.size in 8..12 && tricklePartial.length() in 1..16) { "trickle fails closed quickly: attempts=${trickleOffsets.size} bytes=${tricklePartial.length()} error=${trickle.view().error}" }
    println("Download checks passed: restart/resume Range, pause/cancel, exact SHA and size, model budget, repository traversal, unconfirmed Range restart")
}
