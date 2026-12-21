package nodellm.gateway

import java.io.File

/**
 * The persisted microphone route: survives a new instance, is tied to the build fingerprint, forgets, tolerates a damaged file, writes
 * atomically and only on change; a stored route that is not the best-ranked is re-probed every 10th start or after 24 h.
 */
fun main() {
    val dir = java.nio.file.Files.createTempDirectory("route-cache").toFile()
    val file = File(dir, "mic-route.json")
    val voice = CaptureRoute(7, 48_000, "VOICE_COMMUNICATION")
    val recognition = CaptureRoute(6, 48_000, "VOICE_RECOGNITION")
    val mic = CaptureRoute(1, 16_000, "MIC")
    val plan = listOf(voice, recognition, mic)
    val t0 = 1_000_000_000L
    MicrophoneRouteCache(fileRecordStore(dir), "mic-route.json", "build-A").let {
        check(it.startingRoute("CONVERSATION", plan, t0) == null) { "empty cache" }
        it.remember("CONVERSATION", plan, voice, t0); it.remember("RAW", plan, mic, t0)
    }
    val again = MicrophoneRouteCache(fileRecordStore(dir), "mic-route.json", "build-A")
    check(again.startingRoute("CONVERSATION", plan, t0) == voice && again.startingRoute("RAW", plan, t0) == mic) { "a new process reads the stored routes" }
    check(dir.list()!!.toList() == listOf("mic-route.json")) { "no partial file is left: ${dir.list()!!.toList()}" }
    check(MicrophoneRouteCache(fileRecordStore(dir), "mic-route.json", "build-B").startingRoute("CONVERSATION", plan, t0) == null) { "an OS update (new fingerprint) ignores the stored route" }
    MicrophoneRouteCache(fileRecordStore(dir), "mic-route.json", "build-B").remember("RAW", plan, mic, t0)
    check(MicrophoneRouteCache(fileRecordStore(dir), "mic-route.json", "build-A").startingRoute("CONVERSATION", plan, t0) == null) { "the other build's routes were replaced, not mixed" }
    MicrophoneRouteCache(fileRecordStore(dir), "mic-route.json", "build-B").forget("RAW")
    check(MicrophoneRouteCache(fileRecordStore(dir), "mic-route.json", "build-B").startingRoute("RAW", plan, t0) == null) { "a forgotten route is gone" }
    file.writeText("{not json")
    check(MicrophoneRouteCache(fileRecordStore(dir), "mic-route.json", "build-A").startingRoute("CONVERSATION", plan, t0) == null) { "a damaged file means nothing cached" }
    MicrophoneRouteCache(fileRecordStore(dir), "mic-route.json", "build-A").remember("CONVERSATION", plan, voice, t0)
    check(MicrophoneRouteCache(fileRecordStore(dir), "mic-route.json", "build-A").startingRoute("CONVERSATION", plan, t0) == voice) { "a damaged file is replaced on the next remember" }

    // The best-ranked route is trusted forever and costs no write: asking again, or remembering it again, leaves the file untouched.
    run {
        val best = MicrophoneRouteCache(fileRecordStore(dir), "mic-route.json", "build-A")
        val before = file.readText()
        repeat(50) { check(best.startingRoute("CONVERSATION", plan, t0 + it * 60_000L) == voice) { "best-ranked route, start $it" } }
        best.remember("CONVERSATION", plan, voice, t0 + 999_999L)
        check(file.readText() == before) { "a best-ranked route that is unchanged is not written again" }
        check(best.startingRoute("CONVERSATION", plan, t0 + 30L * 24 * 3_600_000) == voice) { "a best-ranked route is never re-probed for age" }
    }

    // A degraded route (not the best-ranked, e.g. chosen after a transient failure) is not pinned: the plan is probed again on the 10th
    // start, remembering it again restarts the count, and the same happens after 24 hours.
    run {
        val cache = MicrophoneRouteCache(fileRecordStore(dir), "mic-route.json", "build-A")
        cache.remember("CONVERSATION", plan, mic, t0)
        repeat(9) { check(cache.startingRoute("CONVERSATION", plan, t0 + it) == mic) { "degraded route trusted at start ${it + 1}" } }
        check(cache.startingRoute("CONVERSATION", plan, t0 + 10) == null) { "the 10th start re-probes the whole plan" }
        check(cache.startingRoute("CONVERSATION", plan, t0 + 11) == null) { "and keeps asking until a probe is remembered" }
        cache.remember("CONVERSATION", plan, mic, t0 + 12) // the re-probe found nothing better
        check(cache.startingRoute("CONVERSATION", plan, t0 + 13) == mic) { "a fresh probe restarts the count" }
        cache.remember("CONVERSATION", plan, recognition, t0 + 14)
        check(MicrophoneRouteCache(fileRecordStore(dir), "mic-route.json", "build-A").startingRoute("CONVERSATION", plan, t0 + 15) == recognition) { "an improvement replaces the stored route" }
        val day = 24L * 3_600_000
        cache.remember("CONVERSATION", plan, mic, t0)
        check(cache.startingRoute("CONVERSATION", plan, t0 + day - 1) == mic && cache.startingRoute("CONVERSATION", plan, t0 + day) == null) { "24 hours after the probe the plan is probed again" }
        cache.remember("CONVERSATION", plan, mic, t0)
        check(cache.startingRoute("CONVERSATION", plan, t0 - 1) == null) { "a clock that went backwards re-probes" }
        check(cache.startingRoute("CONVERSATION", listOf(voice, recognition), t0) == null) { "a stored route missing from the current plan is ignored" }
    }
    dir.deleteRecursively()
    println("Microphone route cache checks passed: persisted, fingerprint, forget, damaged file, atomic, rank-aware re-probe, no needless writes")
}
