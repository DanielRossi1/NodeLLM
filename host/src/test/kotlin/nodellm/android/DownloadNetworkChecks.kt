package nodellm.android

import nodellm.core.ModelRegistry
import nodellm.core.DownloadNetworkPause
import java.io.File
import java.io.IOException

/** Network loss, short reads and server errors during a transfer: pause or retry with the partial file kept, never a raw requirement text. */
fun main() {
    val root = File("build/download-network-tests").apply { deleteRecursively(); mkdirs() }
    val data = java.nio.ByteBuffer.allocate(24 + 800_000).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        .putInt(0x46554747).putInt(3).putLong(0).putLong(0).array()
    val sha = ModelRegistry.digest(File(root, "fixture.gguf").apply { writeBytes(data) })
    val variant = HubVariant("fixture/model", "a".repeat(40), "fixture.gguf", data.size.toLong(), sha, "MIT")
    val fast = DownloadRetry(baseDelayMillis = 0, maxDelayMillis = 0)
    fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + 5_000_000_000
        while (!condition()) { check(System.nanoTime() < deadline) { "Network fixture timeout" }; Thread.sleep(5) }
    }

    // Connection lost mid-body while offline: PAUSED (not FAILED), partial kept, notice shown, then Range resume completes.
    var online = true
    val lost = ScriptedHub(data, listOf(Step(failAt = 300_000, failure = IOException("Connection reset"))))
    val lostRegistry = ModelRegistry(File(root, "lost"))
    val lostDownload = ModelDownload({ lostRegistry }, lost, {}, { 2_000_000 }, fast, { online })
    online = false; lostDownload.start(variant)
    await { lostDownload.view().state == "PAUSED" }
    val paused = lostDownload.view()
    check(paused.error == null && paused.notice == DownloadNetworkPause.NOTICE_MANUAL_RESUME) { "offline pause: ${paused.error} / ${paused.notice}" }
    check(File(lostRegistry.directory, "${paused.fileName}.partial").length() == 300_000L) { "partial must be kept" }
    online = true; lostDownload.resume()
    await { lostDownload.view().state == "COMPLETED" }
    check(lost.offsets == listOf(null, 300_000L)) { "resume must use Range from kept bytes: ${lost.offsets}" }

    // Short read (stream ends early) is a transient connection error: retried with Range, no failure.
    val short = ScriptedHub(data, listOf(Step(failAt = 200_000)))
    val shortDownload = ModelDownload({ ModelRegistry(File(root, "short")) }, short, {}, { 2_000_000 }, fast)
    shortDownload.start(variant); await { shortDownload.view().state == "COMPLETED" }
    check(short.offsets == listOf(null, 200_000L)) { "short read must resume: ${short.offsets}" }

    // A server 5xx answer is retried; when retries run out the message names the HTTP status, not a Kotlin requirement.
    val server = ScriptedHub(data, List(3) { Step(status = 503) })
    val serverDownload = ModelDownload({ ModelRegistry(File(root, "server")) }, server, {}, { 2_000_000 }, DownloadRetry(maxAttempts = 3, baseDelayMillis = 0, maxDelayMillis = 0))
    serverDownload.start(variant); await { serverDownload.view().state == "FAILED" }
    val failure = serverDownload.view().error.orEmpty()
    check(failure.contains("HTTP 503") && !failure.contains("Failed requirement")) { "server failure text: $failure" }

    // A local-address answer during a network change is retried like a network error, and is never a messageless requirement.
    val local = ScriptedHub(data, listOf(Step(openFailure = IOException("The network resolved huggingface.co to a local address: check the connection"))))
    val localRegistry = ModelRegistry(File(root, "local"))
    online = false
    val localDownload = ModelDownload({ localRegistry }, local, {}, { 2_000_000 }, fast, { online })
    localDownload.start(variant); await { localDownload.view().state == "PAUSED" }
    check(localDownload.view().notice == DownloadNetworkPause.NOTICE_MANUAL_RESUME) { "local answer must pause, not fail" }
    check(DownloadRetry.classify(IOException("local address")) == RetryKind.TRANSIENT)

    // Any unexpected exception reports its class, never the bare default text of a messageless require().
    val text = DownloadMessages.failure(IllegalArgumentException(), 10L, null)!!
    check(text.contains("IllegalArgumentException") && text != "Failed requirement.") { text }
    println("Download network checks passed: offline pause keeps partial and resumes with Range, short read and 5xx retry, local-address pause, actionable failure text")
}
