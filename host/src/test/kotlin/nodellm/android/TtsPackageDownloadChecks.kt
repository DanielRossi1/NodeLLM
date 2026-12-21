package nodellm.android

import com.google.gson.Gson
import nodellm.core.*
import java.io.File
import java.nio.file.Files
import javax.net.ssl.HttpsURLConnection

/** Serves each file of the fixture package by its name; records which files were requested. */
private class PackageHub(val files: MutableMap<String, ByteArray>) : HubHttp() {
    val requested = java.util.concurrent.CopyOnWriteArrayList<String>()
    override fun open(address: String, range: Long?, end: Long?): HttpsURLConnection {
        val name = address.substringAfterLast('/'); requested += name
        return ScriptedHub(files.getValue(name), emptyList()).open(address, range, end)
    }
}

private fun sha(bytes: ByteArray) = java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
private fun content(seed: Int, size: Int) = ByteArray(size) { ((it * 31 + seed) and 255).toByte() }

private fun fixture(data: Map<String, ByteArray>): TtsPackageManifest {
    val roles = listOf("duration_predictor", "text_encoder", "vector_estimator")
    return TtsCatalog.SUPERTONIC_3_INT8.copy(id = "fixture-voice", name = "Fixture voice", files = data.entries.mapIndexed { index, (name, bytes) ->
        TtsPackageFile(roles[index], name, bytes.size.toLong(), sha(bytes)) }).validate()
}

private fun awaitState(download: TtsPackageDownload, vararg states: String): TtsDownloadState {
    val deadline = System.nanoTime() + 20_000_000_000L
    while (true) {
        val view = download.view()
        if (view.state in states) return view
        check(System.nanoTime() < deadline) { "timed out in ${view.state}: ${view.error}" }
        Thread.sleep(5)
    }
}

fun main() {
    val root = Files.createTempDirectory("tts-download-checks").toFile()
    try {
        val data = linkedMapOf("a.onnx" to content(1, 3000), "b.onnx" to content(2, 5000), "c.json" to content(3, 200))
        val manifest = fixture(data)
        fun build(dir: File, hub: PackageHub, online: () -> Boolean = { true }, changed: () -> Unit = {}): TtsPackageDownload {
            val known = { id: String -> manifest.takeIf { it.id == id } }
            return TtsPackageDownload({ dir }, { fileTtsPackageStore(dir, known) }, hub, changed, DownloadRetry(baseDelayMillis = 0, maxDelayMillis = 0), online, catalog = known)
        }

        // A whole download: every file verified, one atomic package, journal says COMPLETED, files byte-identical.
        run {
            val dir = File(root, "full").apply { mkdirs() }
            val hub = PackageHub(data.toMutableMap()); val download = build(dir, hub)
            check(download.view().state == "IDLE")
            check(runCatching { download.start("unknown") }.exceptionOrNull() is IllegalArgumentException)
            download.start("fixture-voice")
            val done = awaitState(download, "COMPLETED", "FAILED")
            check(done.state == "COMPLETED" && done.received == manifest.bytes && done.total == manifest.bytes && done.error == null) { "$done" }
            val installed = fileTtsPackageStore(dir) { manifest }.list().single()
            data.forEach { (name, bytes) -> check(File(installed.folder, name).readBytes().contentEquals(bytes)) { "$name content" } }
            check(File(dir, "tts").listFiles()!!.none { it.name.endsWith(".partial") } && hub.requested.toSet() == data.keys)
            check(runCatching { download.start("fixture-voice") }.exceptionOrNull() is IllegalStateException) { "an installed package is not downloaded again" }
            val reopened = build(dir, hub).view()
            check(reopened.state == "COMPLETED") { "the journal survives a restart: $reopened" }
        }

        // A cancel that arrives while a file is verified is not overwritten by the worker's own VERIFYING/DOWNLOADING transitions: the download ends IDLE and the partial folder is gone.
        run {
            val dir = File(root, "cancel-verify").apply { mkdirs() }
            val hub = PackageHub(data.toMutableMap())
            lateinit var download: TtsPackageDownload
            var cancelled = false; var seen: String? = null
            download = build(dir, hub, changed = { if (!cancelled && download.view().state == "VERIFYING") { cancelled = true; seen = download.cancel().state } })
            download.start("fixture-voice")
            val end = awaitState(download, "IDLE", "COMPLETED", "FAILED", "PAUSED")
            check(cancelled && seen == "CANCELLING") { "the cancel hit the verifying worker: $seen" }
            check(end.state == "IDLE" && fileTtsPackageStore(dir) { manifest }.list().isEmpty()) { "cancel wins over verification: $end" }
        }

        // A corrupted file fails the checksum, is discarded and nothing is published; the verified files stay for the resume.
        run {
            val dir = File(root, "corrupt").apply { mkdirs() }
            val broken = data.toMutableMap().apply { this["b.onnx"] = content(9, 5000) }
            val hub = PackageHub(broken); val download = build(dir, hub)
            download.start("fixture-voice")
            val failed = awaitState(download, "FAILED")
            check(failed.error!!.contains("checksum", true)) { "checksum failure is named: ${failed.error}" }
            val store = fileTtsPackageStore(dir) { manifest }
            check(store.list().isEmpty()) { "a partial package is never listed" }
            val partial = store.partialDirectory(failed.installId!!)
            check(File(partial, "a.onnx").isFile && !File(partial, "b.onnx").exists() && !File(partial, "b.onnx.part").exists()) { "the good file stays, the bad one is gone" }
            broken["b.onnx"] = data.getValue("b.onnx"); hub.requested.clear()
            download.resume()
            check(awaitState(download, "COMPLETED", "FAILED").state == "COMPLETED")
            check(hub.requested.toSet() == setOf("b.onnx", "c.json")) { "resume fetched only the unfinished files: ${hub.requested}" }
            check(File(store.list().single().file("text_encoder")!!).readBytes().contentEquals(data.getValue("b.onnx")))
        }

        // A kill between files: the journal says DOWNLOADING, the first file is done. The next run reports PAUSED and resumes at the second file.
        run {
            val dir = File(root, "killed").apply { mkdirs() }
            val store = fileTtsPackageStore(dir) { manifest }
            val install = store.begin()
            File(store.partialDirectory(install), "a.onnx").writeBytes(data.getValue("a.onnx"))
            File(store.partialDirectory(install), "b.onnx.part").writeBytes(data.getValue("b.onnx").copyOf(1234))
            File(dir, "tts-download.json").writeText(Gson().toJson(TtsDownloadState("fixture-voice", install, "DOWNLOADING", "b.onnx", 4234, manifest.bytes)))
            val hub = PackageHub(data.toMutableMap()); val download = build(dir, hub)
            val view = download.view()
            check(view.state == "PAUSED" && view.error!!.contains("Resume") && store.partialDirectory(install).isDirectory) { "restored as paused: $view" }
            check(runCatching { download.start("fixture-voice") }.exceptionOrNull() is IllegalStateException) { "a paused download blocks a new one" }
            download.resume()
            check(awaitState(download, "COMPLETED", "FAILED").state == "COMPLETED")
            check("a.onnx" !in hub.requested) { "the finished file is not fetched again: ${hub.requested}" }
            check(store.list().single().id == install)
        }

        // A journal that is not valid blocks with an actionable state; cancel resets it and discards the partial folder.
        run {
            val dir = File(root, "journal").apply { mkdirs() }
            File(dir, "tts-download.json").writeText("{broken")
            val download = build(dir, PackageHub(data.toMutableMap()))
            check(download.view().let { it.state == "FAILED" && it.error!!.contains("Cancel") })
            check(download.cancel().state == "IDLE" && build(dir, PackageHub(data.toMutableMap())).view().state == "IDLE")
            val store = fileTtsPackageStore(dir) { manifest }
            val install = store.begin()
            File(dir, "tts-download.json").writeText(Gson().toJson(TtsDownloadState("fixture-voice", install, "PAUSED", received = 10, total = manifest.bytes)))
            val paused = build(dir, PackageHub(data.toMutableMap()))
            check(paused.cancel().state == "IDLE" && !store.partialDirectory(install).exists()) { "cancel discards the partial folder" }
            File(dir, "tts-download.json").writeText(Gson().toJson(TtsDownloadState("not-in-catalog", null, "PAUSED")))
            check(build(dir, PackageHub(data.toMutableMap())).view().state == "FAILED") { "a journal naming an unknown package is invalid" }
        }

        // Offline: the transfer pauses (partial kept) instead of failing.
        run {
            val dir = File(root, "offline").apply { mkdirs() }
            var online = true
            val failing = object : HubHttp() { override fun open(address: String, range: Long?, end: Long?): HttpsURLConnection { online = false; throw java.io.IOException("network down") } }
            val known = { id: String -> manifest.takeIf { it.id == id } }
            val download = TtsPackageDownload({ dir }, { fileTtsPackageStore(dir, known) }, failing, {}, DownloadRetry(baseDelayMillis = 0, maxDelayMillis = 0), { online }, catalog = known)
            download.start("fixture-voice")
            val paused = awaitState(download, "PAUSED", "FAILED")
            check(paused.state == "PAUSED" && paused.pausedByNetwork && paused.notice != null) { "offline pauses: $paused" }
        }

        // VoiceModels: the library payload, selection merge, removal.
        run {
            val dir = File(root, "models").apply { mkdirs() }
            val hub = PackageHub(data.toMutableMap())
            val models = VoiceModels(dir, hub, {}, status = { mapOf("available" to false, "code" to "NO_MODEL") }, catalog = listOf(manifest))
            val empty = models.library()
            @Suppress("UNCHECKED_CAST") val view = (empty["packages"] as List<Map<String, Any?>>).single()
            check(view["id"] == "fixture-voice" && view["installed"] == null && view["active"] == false && empty["active"] == null)
            check((empty["download"] as Map<*, *>)["state"] == "IDLE" && (empty["status"] as Map<*, *>)["code"] == "NO_MODEL")
            check(listOf("name", "family", "languages", "defaultLanguage", "sampleRate", "bytes", "voices", "license", "syntheticNotice").all { it in view })
            check(((view["license"] as Map<*, *>)["notice"] as String).contains("(e)"))
            models.download.start("fixture-voice"); awaitState(models.download, "COMPLETED", "FAILED")
            val id = models.store.list().single().id
            check(runCatching { models.select(UUIDsNone, null, null) }.isFailure) { "an uninstalled package cannot be selected" }
            models.select(id, 3, 1.1f)
            check(models.selection().current() == TtsSelection(id, 3, 1.1f))
            models.select(id, null, 0.9f)
            check(models.selection().current() == TtsSelection(id, 3, 0.9f)) { "a null voice keeps the stored one" }
            check(runCatching { models.select(id, 99, null) }.isFailure) { "an unknown voice is refused" }
            @Suppress("UNCHECKED_CAST") val after = models.library()
            check((after["active"] as Map<*, *>)["id"] == id && ((after["packages"] as List<Map<String, Any?>>).single()["active"] == true) && (((after["packages"] as List<Map<String, Any?>>).single()["installed"]) as Map<*, *>)["id"] == id)
            check(models.active.current()?.voice == 3)
            models.remove(id)
            check(models.store.list().isEmpty() && models.selection().current() == null && models.active.current() == null) { "removal clears the selection" }
            models.select(null, null, null)
        }
    } finally { root.deleteRecursively() }
    println("TtsPackageDownloadChecks passed")
}

private const val UUIDsNone = "00000000-0000-0000-0000-000000000000"
