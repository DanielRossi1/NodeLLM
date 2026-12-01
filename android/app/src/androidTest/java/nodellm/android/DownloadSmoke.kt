package nodellm.android

import android.app.Instrumentation
import android.content.Context
import android.os.Bundle
import android.os.PowerManager

/**
 * Test task: downloads one GGUF through the node's own Hugging Face path (HubCatalog, HubHttp, ModelDownload) and returns
 * a report. The size ceiling is local to this run; the master's preference is not changed. Arguments: repository (owner/name),
 * file (GGUF path), revision (40-hex commit, optional: the latest one when absent), sha256 (optional: must match the Hub),
 * maxBytes (default 8 GiB), timeoutMin (default 90).
 */
object DownloadSmoke {
    fun run(instrumentation: Instrumentation, arguments: Bundle): Map<String, Any?> {
        val node = (instrumentation.targetContext.applicationContext as NodeApplication).node
        val wake = (instrumentation.targetContext.getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "nodellm:smoke-download")
        wake.acquire(4 * 60 * 60 * 1000L)
        try {
            val repository = arguments.getString("repository") ?: error("Missing repository argument")
            val path = arguments.getString("file") ?: error("Missing file argument")
            val maxBytes = arguments.getString("maxBytes")?.toLong() ?: 8L * 1024 * 1024 * 1024
            val timeoutNs = (arguments.getString("timeoutMin")?.toLong() ?: 90L) * 60_000_000_000L
            val http = HubHttp()
            val catalog = HubCatalog(http)
            val revision = arguments.getString("revision") ?: catalog.variants(repository)["revision"] as String
            val variant = catalog.resolve(repository, revision, path)
            arguments.getString("sha256")?.let { expected -> check(variant.sha256 == expected) { "Hub sha256 differs from the requested one" } }
            val report = linkedMapOf<String, Any?>("variant" to mapOf("repository" to variant.repository, "revision" to variant.revision,
                "path" to variant.path, "bytes" to variant.bytes, "sha256" to variant.sha256, "license" to variant.license))
            val downloads = ModelDownload({ node.modelStorage.registry }, http, {}, { maxBytes })
            val started = System.nanoTime()
            // A matching interrupted or paused download continues from its partial file (HTTP Range); otherwise start anew.
            val previous = downloads.view()
            val continues = previous.variant?.sha256 == variant.sha256 && previous.state in setOf("FAILED", "PAUSED")
            var state = if (continues) downloads.resume() else downloads.start(variant)
            var resumes = 0
            fun resumable(current: ModelDownloadState) = current.state == "FAILED" && current.error?.contains("interrupted") == true && resumes < 200
            while (state.state != "COMPLETED" && !(state.state == "FAILED" && !resumable(state))) {
                check(System.nanoTime() - started < timeoutNs) { "Download timed out in state ${state.state}" }
                Thread.sleep(5_000)
                state = downloads.view()
                // Network interruptions resume from the verified partial file; other failures stop the run.
                if (resumable(state)) { resumes++; state = downloads.resume() }
            }
            val seconds = (System.nanoTime() - started) / 1e9
            check(state.state == "COMPLETED") { "Download failed: ${state.error}" }
            report["download"] = mapOf("state" to state.state, "fileName" to state.fileName, "bytes" to variant.bytes, "resumes" to resumes,
                "seconds" to seconds, "megabytesPerSecond" to variant.bytes / 1e6 / seconds)
            return report
        } finally {
            if (wake.isHeld) wake.release()
        }
    }
}
