package nodellm.android

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import javax.net.ssl.HttpsURLConnection
import nodellm.core.DownloadNetworkPause

/**
 * Fetches the missing bytes of a variant. Each attempt resolves the Hub URL again and resumes from the partial file's size.
 * Transient failures back off with a capped delay; an offline phone pauses with the partial file kept (see [DownloadNetworkPause]).
 * [report] receives received bytes, consecutive failures and a notice for the UI (null when there is nothing to say).
 */
class DownloadTransfer(private val http: HubHttp, private val retry: DownloadRetry, private val online: () -> Boolean,
                       private val stopped: () -> Boolean, private val report: (Long, Int, String?) -> Unit,
                       private val waitingNotice: () -> String = { DownloadNetworkPause.NOTICE_MANUAL_RESUME }) {
    fun fetch(variant: HubVariant, partial: File) {
        var failures = 0; var tinyStreak = 0; var restarted = false; var unconfirmed = false
        while (partial.length() < variant.bytes) {
            val before = partial.length()
            try { attempt(variant, partial, failures) } catch (error: Exception) {
                if (stopped()) throw error
                if (error is RemoteComplete) return // the server holds exactly the bytes already on disk: the caller verifies size and checksum
                if (error is RangeUnconfirmed && !unconfirmed) { unconfirmed = true; backoff(retry.delayMillis(1)); continue } // maybe transient: look once more before discarding
                if (error is RangeNotSatisfiable || error is RangeUnconfirmed) {
                    // A stale partial file (the remote file changed or shrank): discard it and fetch from byte 0, once per download.
                    RandomAccessFile(partial, "rw").use { it.setLength(0) }
                    if (restarted) throw IOException("The server rejected the resume position again; delete the partial download and start again", error)
                    restarted = true; continue
                }
                val kind = DownloadRetry.classify(error) ?: throw error
                val progress = partial.length() - before
                if (progress > 0) {
                    failures = 0
                    // A trickle that resets the failure counter on every attempt would loop forever and hold the single download slot.
                    if (progress < TINY_PROGRESS_BYTES) { tinyStreak++; if (tinyStreak >= MAX_TINY_ATTEMPTS) throw IOException("The download is making too little progress; check the connection and resume") }
                    else tinyStreak = 0
                }
                if (!online()) { report(partial.length(), failures, waitingNotice()); throw DownloadNetworkPause(partial.length()) }
                failures++
                val limit = retry.limitFor(kind)
                if (failures >= limit) { report(partial.length(), failures, null); throw error }
                val delay = retry.delayMillis(failures)
                report(partial.length(), failures, "${DownloadRetry.cause(error)}. Retrying in ${(delay + 999) / 1000} s (attempt ${failures + 1} of $limit).")
                backoff(delay)
            }
        }
    }

    private fun attempt(variant: HubVariant, partial: File, failures: Int) {
        var offset = partial.length()
        report(offset, failures, null)
        val connection = http.open(variant.url(), offset.takeIf { it > 0 })
        try {
            val status = connection.responseCode
            if (status == 416 && offset > 0) throw refusedResume(connection, offset)
            if (status !in setOf(200, 206)) throw HubStatusException(status)
            var end = variant.bytes
            if (status == 200) offset = 0 else end = resumeEnd(connection, offset, variant.bytes, partial)
            var saved = System.nanoTime()
            RandomAccessFile(partial, "rw").use { output ->
                if (offset == 0L) output.setLength(0)
                output.seek(offset)
                connection.inputStream.use { input ->
                    val buffer = ByteArray(262_144)
                    while (true) {
                        checkRunning()
                        val count = input.read(buffer); if (count < 0) break
                        require(offset + count <= end) { "The download is larger than its declared size" }
                        output.write(buffer, 0, count); offset += count
                        if (System.nanoTime() - saved > 1_000_000_000) { report(offset, failures, null); saved = System.nanoTime() }
                    }
                }
                if (offset != end) throw IOException("The connection closed after $offset of $end bytes")
                output.fd.sync()
            }
        } finally { connection.disconnect() }
    }

    /** A 206 must confirm the requested start and the full size; otherwise the partial file is discarded and the download restarts. */
    private fun resumeEnd(connection: HttpsURLConnection, offset: Long, total: Long, partial: File): Long {
        val range = Regex("bytes ([0-9]+)-([0-9]+)/([0-9]+)").matchEntire(connection.getHeaderField("Content-Range") ?: "")
        val valid = range != null && range.groupValues[1].toLong() == offset && range.groupValues[3].toLong() == total &&
            range.groupValues[2].toLong() in offset until total
        if (!valid || range == null) {
            partial.writeBytes(ByteArray(0))
            throw IOException("The server did not confirm the resume range: restarting the download")
        }
        return range.groupValues[2].toLong() + 1
    }

    /** Reads the remote size a 416 reports ("Content-Range: bytes * /N"): equal to the partial file means it is already complete, otherwise it is stale; no size means unconfirmed. */
    private fun refusedResume(connection: HttpsURLConnection, offset: Long): IOException {
        val size = Regex("bytes \\*/([0-9]+)").matchEntire(connection.getHeaderField("Content-Range") ?: "")?.groupValues?.get(1)?.toLongOrNull()
        return when {
            size == null -> RangeUnconfirmed()
            size == offset -> RemoteComplete()
            else -> RangeNotSatisfiable()
        }
    }

    /** The server refused the resume offset (HTTP 416) with a size that differs from the partial file: it is emptied and the transfer restarts from 0. */
    private class RangeNotSatisfiable : IOException("The server rejected the resume position: restarting the download")
    /** A 416 without a remote size: retried once before the partial file is discarded. */
    private class RangeUnconfirmed : IOException("The server rejected the resume position without a size")
    /** A 416 whose reported size equals the partial file: nothing is left to download. */
    private class RemoteComplete : IOException("The partial download is already complete")

    private companion object { const val TINY_PROGRESS_BYTES = 65_536L; const val MAX_TINY_ATTEMPTS = 8 }

    private fun checkRunning() = check(!stopped()) { "Download paused" }

    private fun backoff(millis: Long) {
        val end = System.nanoTime() + millis * 1_000_000
        while (System.nanoTime() < end) { checkRunning(); Thread.sleep(minOf(100L, millis)) }
        checkRunning()
    }

}
