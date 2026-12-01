package nodellm.android

import java.io.File
import nodellm.core.ModelRegistry

/** Real Range transfer in an isolated test library, without changing the master's download journal. */
object DownloadResumeSmoke {
    fun check(node: NodeRuntime, variant: HubVariant): Map<String,Any> {
        val directory = File(node.context.filesDir,"smoke/download-${java.util.UUID.randomUUID()}")
        val ranges = java.util.Collections.synchronizedList(mutableListOf<Pair<Long?,Int>>())
        val http = object : HubHttp() {
            override fun open(address: String, range: Long?, end: Long?): javax.net.ssl.HttpsURLConnection =
                super.open(address,range,end).also { ranges.add(range to it.responseCode) }
        }
        val download = ModelDownload({ModelRegistry(directory)},http,{}, { variant.bytes })
        fun await(condition: () -> Boolean) {
            val deadline = System.nanoTime()+60_000_000_000L
            while (!condition()) {
                val state = download.view(); check(state.state != "FAILED") { state.error ?: "Download failed" }
                check(System.nanoTime() < deadline) { "Download fixture timed out" }; Thread.sleep(10)
            }
        }
        try {
            download.start(variant); await { download.view().received > 0 }
            download.pause(); await { download.view().state == "PAUSED" }
            val offset = download.view().received
            check(offset in 1 until variant.bytes)
            download.resume(); await { synchronized(ranges) { ranges.any { it.first == offset && it.second == 206 } } }
            await { download.view().received > offset }
            download.cancel(); await { download.view().state == "IDLE" }
            check(directory.listFiles().orEmpty().none { it.name.endsWith(".partial") || it.name.endsWith(".gguf") })
            return mapOf("realPauseResume" to true,"resumeOffsetBytes" to offset,"http206" to true,"cancelRemovedPartial" to true,"productionJournalUntouched" to true)
        } finally {
            download.cancel()
            await { download.view().state == "IDLE" }
            check(!directory.exists() || directory.deleteRecursively())
        }
    }
}
