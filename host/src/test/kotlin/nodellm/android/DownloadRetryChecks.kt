package nodellm.android

import nodellm.core.ModelRegistry
import nodellm.core.DownloadNetworkPause
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicBoolean

private class Run(val hub: ScriptedHub, val download: ModelDownload, val registry: ModelRegistry)

private fun await(condition: () -> Boolean) {
    val deadline = System.nanoTime() + 5_000_000_000
    while (!condition()) { check(System.nanoTime() < deadline) { "Retry fixture timeout" }; Thread.sleep(5) }
}

fun main() {
    val root = File("build/download-retry-tests").apply { deleteRecursively(); mkdirs() }
    val data = java.nio.ByteBuffer.allocate(24 + 800_000).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        .putInt(0x46554747).putInt(3).putLong(0).putLong(0).array()
    val sha = ModelRegistry.digest(File(root, "fixture.gguf").apply { writeBytes(data) })
    val variant = HubVariant("fixture/model", "a".repeat(40), "fixture.gguf", data.size.toLong(), sha, "MIT")
    val fast = DownloadRetry(baseDelayMillis = 0, maxDelayMillis = 0)
    fun start(name: String, steps: List<Step>, retry: DownloadRetry = fast, online: () -> Boolean = { true },
              target: HubVariant = variant): Run {
        val hub = ScriptedHub(data, steps); val registry = ModelRegistry(File(root, name))
        val download = ModelDownload({ registry }, hub, {}, { 2_000_000 }, retry, online)
        download.start(target); return Run(hub, download, registry)
    }
    fun assertCompleteFile(run: Run) {
        val entry = run.registry.list().single()
        check(entry.sha256 == sha && run.registry.file(entry.id).readBytes().contentEquals(data)) { "completed file differs" }
    }

    // A read timeout mid-stream keeps the bytes already written and resumes from them.
    val timeout = start("timeout", listOf(Step(failAt = 300_000, failure = SocketTimeoutException("Read timed out"))))
    await { timeout.download.view().state == "COMPLETED" }
    check(timeout.hub.offsets == listOf(null, 300_000L)) { "resume from kept bytes: ${timeout.hub.offsets}" }; assertCompleteFile(timeout)

    // An expired signed link (403) is renewed by a new attempt, which resolves the Hub URL again.
    val expired = start("expired", listOf(Step(status = 403)))
    await { expired.download.view().state == "COMPLETED" }
    check(expired.hub.offsets.size == 2) { "one renewal: ${expired.hub.offsets.size} requests" }

    // Repeated 503 stops after the attempt budget, with the real HTTP cause.
    val exhausted = start("exhausted", List(30) { Step(status = 503) })
    await { exhausted.download.view().state == "FAILED" }
    check(exhausted.hub.offsets.size == 8 && exhausted.download.view().error == "Hugging Face answered HTTP 503") { "503 budget" }

    // A server that ignores Range restarts from zero instead of appending to the partial file.
    val ignored = start("range-ignored", listOf(Step(failAt = 262_144, failure = IOException("Connection reset")), Step(ignoreRange = true)))
    await { ignored.download.view().state == "COMPLETED" }
    check(ignored.hub.offsets == listOf(null, 262_144L)); assertCompleteFile(ignored)

    // A 206 whose Content-Range does not confirm the start discards the partial file and restarts.
    val badRange = start("bad-range", listOf(Step(failAt = 262_144, failure = IOException("Connection reset")), Step(badRange = true)))
    await { badRange.download.view().state == "COMPLETED" }
    check(badRange.hub.offsets == listOf(null, 262_144L, null)) { "restart after bad range: ${badRange.hub.offsets}" }; assertCompleteFile(badRange)

    // A body that ends early (fewer bytes than declared) is an interruption, not a valid short file.
    val truncated = start("truncated", listOf(Step(failAt = 100_000)))
    await { truncated.download.view().state == "COMPLETED" }
    check(truncated.hub.offsets == listOf(null, 100_000L)); assertCompleteFile(truncated)

    // Cancel during backoff stops the worker: no further request after the cancel returns.
    val slow = DownloadRetry(baseDelayMillis = 200, maxDelayMillis = 200)
    val cancelled = start("cancel", List(50) { Step(status = 503) }, slow)
    await { cancelled.download.view().notice != null }
    cancelled.download.cancel(); await { cancelled.download.view().state == "IDLE" }
    val opened = cancelled.hub.offsets.size; Thread.sleep(600)
    check(cancelled.hub.offsets.size == opened) { "request after cancel" }

    // Pause during backoff is a pause, not an error, and clears the retry notice.
    val paused = start("pause", List(50) { Step(status = 503) }, slow)
    await { paused.download.view().notice != null }
    paused.download.pause(); await { paused.download.view().state == "PAUSED" }
    check(paused.download.view().error == null && paused.download.view().notice == null) { "pause during backoff" }

    // Offline is a pause, not a failure: no attempt is spent, the partial file is kept, and Resume continues once the network returns.
    val network = AtomicBoolean(false)
    val offline = start("offline", listOf(Step(status = 503)), fast, { network.get() })
    await { offline.download.view().state == "PAUSED" }
    check(offline.download.view().notice == DownloadNetworkPause.NOTICE_MANUAL_RESUME && offline.hub.offsets.size == 1) { "offline pause spent attempts: ${offline.hub.offsets.size}" }
    network.set(true); offline.download.resume(); await { offline.download.view().state == "COMPLETED" }
    check(offline.hub.offsets.size == 2); assertCompleteFile(offline)

    // SHA mismatch is final: the file is discarded and not retried.
    val mismatch = start("sha", emptyList(), target = variant.copy(sha256 = "0".repeat(64)))
    await { mismatch.download.view().state == "FAILED" }
    check(mismatch.hub.offsets.size == 1 && mismatch.download.view().error!!.contains("Invalid checksum")) { "checksum final" }

    // A missing repository (404) is final and is not retried.
    val missing = start("missing", listOf(Step(status = 404)))
    await { missing.download.view().state == "FAILED" }
    check(missing.hub.offsets.size == 1 && missing.download.view().error == "Repository or variant unavailable") { "404 final" }

    // Policy, classification and user-facing causes.
    val policy = DownloadRetry()
    check((1..8).map { policy.delayMillis(it) } == listOf(2_000L, 4_000L, 8_000L, 16_000L, 32_000L, 60_000L, 60_000L, 60_000L)) { "backoff" }
    check(policy.limitFor(RetryKind.EXPIRED_LINK) == 2 && policy.limitFor(RetryKind.TRANSIENT) == 8) { "limits" }
    check(DownloadRetry.classify(SocketTimeoutException()) == RetryKind.TRANSIENT && DownloadRetry.classify(HubStatusException(503)) == RetryKind.TRANSIENT)
    check(DownloadRetry.classify(HubStatusException(403)) == RetryKind.EXPIRED_LINK && DownloadRetry.classify(HubStatusException(404)) == null)
    check(DownloadRetry.classify(IOException("No space left on device")) == null && DownloadRetry.classify(IllegalStateException("x")) == null)
    check(DownloadRetry.cause(SocketTimeoutException("Read timed out")) == "Connection timed out")
    check(DownloadRetry.cause(HubStatusException(403)) == "The download link expired (HTTP 403)")
    check(DownloadMessages.failure(SocketTimeoutException("Read timed out"), 1_000, 1L shl 40, 8) ==
        "The download was interrupted (Connection timed out) after 8 attempts. Check the network and resume.")
    println("Download retry checks passed: timeout resume, expired link renewal, 503 budget, Range ignored and unconfirmed restart, truncated body, cancel and pause during backoff, offline wait, checksum and 404 final")
}
