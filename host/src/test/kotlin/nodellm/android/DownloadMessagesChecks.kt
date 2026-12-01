package nodellm.android

import java.io.IOException

/** BUG-019: a write error with the disk full advises freeing storage, not checking the network; messages are English. */
fun main() {
    val mib = 1L shl 20
    val remaining = 1_000 * mib
    // Start check: same threshold as before (remaining + 64 MiB), now an English message with the amount to free.
    check(!DownloadMessages.storageShort(remaining, remaining + 64 * mib) && DownloadMessages.storageShort(remaining, remaining + 64 * mib - 1))
    check(DownloadMessages.notEnoughStorage(remaining, 900 * mib) == "Not enough free storage on the phone: free 164 MiB and try again.")
    check(DownloadMessages.notEnoughStorage(remaining, remaining + 64 * mib - 1).contains("free 1 MiB"))
    // Write error while the disk is full (ENOSPC surfaces as IOException), with or without a message.
    for (error in listOf(IOException("write failed: ENOSPC (No space left on device)"), IOException()))
        check(DownloadMessages.failure(error, remaining, 10 * mib)!!.startsWith("Not enough free storage")) { error.toString() }
    // Network error with enough space, or space unreadable: unchanged network advice.
    check(DownloadMessages.failure(IOException("Connection reset"), remaining, 10_000 * mib) == "The download was interrupted (Connection lost). Check the network and resume.")
    check(DownloadMessages.failure(IOException("Connection reset"), remaining, null) == "The download was interrupted (Connection lost). Check the network and resume.")
    // Other failures keep their own bounded message, whatever the free space.
    check(DownloadMessages.failure(IllegalStateException("Invalid checksum: the file was discarded"), remaining, 0) == "Invalid checksum: the file was discarded")
    check(DownloadMessages.failure(IllegalStateException("x".repeat(500)), remaining, 0)!!.length == 200)
    check(DownloadMessages.failure(IllegalStateException(), remaining, 0)!!.contains("IllegalStateException")) // A messageless failure names its class: never a blank or a bare "Failed requirement."
    // r1b, import from a file: a write error with the disk almost full is a storage message that keeps its cause.
    val enospc = java.io.IOException("write failed: ENOSPC (No space left on device)")
    val full = DownloadMessages.importFailure(enospc, 4096)
    check(full is IllegalStateException && "Not enough free storage" in full.message!! && full.cause === enospc)
    check(DownloadMessages.importFailure(enospc, DownloadMessages.MARGIN) === enospc) { "free space left: the original error" }
    check(DownloadMessages.importFailure(enospc, null) === enospc) { "free space unreadable: the original error" }
    val invalid = IllegalArgumentException("Not a GGUF file")
    check(DownloadMessages.importFailure(invalid, 0) === invalid) { "a non-I/O failure is never relabelled" }
    println("Download message checks passed: start threshold, disk-full write errors, network errors, other failures, import")
}
