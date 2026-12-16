package nodellm.android

import nodellm.core.ModelRegistry
import nodellm.core.DownloadAutoResume
import nodellm.core.DownloadNetworkPause
import java.io.File
import java.io.IOException

/** A download resumes by itself only when network loss paused it; a user pause, an offline phone or a stopped service wait. */
fun main() {
    fun decide(state: String = "PAUSED", byNetwork: Boolean = true, variant: Boolean = true, service: Boolean = true,
               worker: Boolean = false, online: Boolean = true) = DownloadAutoResume.shouldResume(state, byNetwork, variant, service, worker, online)
    check(decide()) { "a network pause resumes once the network is back" }
    check(!decide(byNetwork = false)) { "a user pause must never resume by itself" }
    check(!decide(online = false)) { "no resume while offline" }
    check(!decide(service = false)) { "no resume without the node service" }
    check(!decide(worker = true)) { "no second worker while one runs" }
    check(!decide(state = "FAILED") && !decide(state = "COMPLETED") && !decide(state = "DOWNLOADING")) { "only a paused download resumes" }
    check(!decide(variant = false)) { "a download without its variant has nothing to resume" }

    val root = File("build/download-autoresume-tests").apply { deleteRecursively(); mkdirs() }
    val data = java.nio.ByteBuffer.allocate(24 + 800_000).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        .putInt(0x46554747).putInt(3).putLong(0).putLong(0).array()
    val sha = ModelRegistry.digest(File(root, "fixture.gguf").apply { writeBytes(data) })
    val variant = HubVariant("fixture/model", "a".repeat(40), "fixture.gguf", data.size.toLong(), sha, "MIT")
    val fast = DownloadRetry(baseDelayMillis = 0, maxDelayMillis = 0)
    fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + 5_000_000_000
        while (!condition()) { check(System.nanoTime() < deadline) { "Auto-resume fixture timeout" }; Thread.sleep(5) }
    }

    // Network loss pauses (flag set), the phone is still offline: nothing resumes; back online with the service: Range resume completes.
    var online = false
    val hub = ScriptedHub(data, listOf(Step(failAt = 300_000, failure = IOException("Connection reset"))))
    val lost = ModelDownload({ ModelRegistry(File(root, "lost")) }, hub, {}, { 2_000_000 }, fast, { online }, { true })
    lost.start(variant); await { lost.view().state == "PAUSED" }
    check(lost.view().pausedByNetwork) { "a network pause is marked" }
    check(lost.view().notice == DownloadNetworkPause.NOTICE_AUTO_RESUME) { "armed service: the notice says it resumes by itself: ${lost.view().notice}" }
    check(!lost.networkRestored(serviceRunning = true)) { "offline: no auto-resume" }
    online = true
    check(!lost.networkRestored(serviceRunning = false)) { "no auto-resume without the node service" }
    check(lost.networkRestored(serviceRunning = true)) { "network back: the download resumes" }
    await { lost.view().state == "COMPLETED" }
    check(hub.offsets == listOf(null, 300_000L)) { "auto-resume must use Range from the kept bytes: ${hub.offsets}" }
    check(!lost.view().pausedByNetwork) { "a finished download carries no pause flag" }

    // A user pause after the network loss is a user pause: returning network does not resume it.
    online = false
    val userHub = ScriptedHub(data, listOf(Step(failAt = 200_000, failure = IOException("Connection reset"))))
    val user = ModelDownload({ ModelRegistry(File(root, "user")) }, userHub, {}, { 2_000_000 }, fast, { online }, { false })
    user.start(variant); await { user.view().state == "PAUSED" }
    check(user.view().notice == DownloadNetworkPause.NOTICE_MANUAL_RESUME) { "no node service: the notice asks for Resume" }
    user.pause()
    check(!user.view().pausedByNetwork) { "a user pause clears the network marker" }
    online = true
    check(!user.networkRestored(serviceRunning = true)) { "a user pause never resumes by itself" }
    check(user.view().state == "PAUSED" && userHub.offsets.size == 1) { "user pause: state ${user.view().state}, attempts ${userHub.offsets.size}" }

    // A download without a network pause (no flag) is not touched by the network either.
    val fresh = ModelDownload({ ModelRegistry(File(root, "fresh")) }, ScriptedHub(data, emptyList()), {}, { 2_000_000 }, fast, { true })
    check(!fresh.networkRestored(serviceRunning = true)) { "an idle node has nothing to resume" }
    check(DownloadNetworkPause.notice(true) == "Paused: no network. It resumes when the connection is back.")
    check(DownloadNetworkPause.notice(false) == "Paused: no network. Tap Resume when the connection is back.")
    println("Download auto-resume checks passed: decision table, network pause resumes with Range, user pause and offline stay paused")
}
