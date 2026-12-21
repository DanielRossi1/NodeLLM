package nodellm.gateway

/** Route probing: zero-filled routes are skipped, the first route with signal wins, silence everywhere is reported, caching reorders. */
private var now = 0L // fake clock in nanoseconds: every read takes 40 ms, every sleep its length

private class FakeStream(val script: (Int) -> Int, val value: Short = 0) : RouteStream {
    var reads = 0; var closed = false
    override fun read(buffer: ShortArray): Int {
        now += 40_000_000
        val n = script(reads++).coerceAtMost(buffer.size)
        if (n > 0) buffer.fill(value, 0, n)
        return n
    }
    override fun close() { closed = true }
}

fun main() {
    val voice48 = CaptureRoute(7, 48_000, "VOICE_COMMUNICATION")
    val voice16 = CaptureRoute(7, 16_000, "VOICE_COMMUNICATION")
    val mic48 = CaptureRoute(1, 48_000, "MIC")
    val routes = listOf(voice48, voice16, mic48)
    val logs = ArrayList<String>()
    fun selector(streams: Map<CaptureRoute, RouteStream?>, opened: MutableList<CaptureRoute> = ArrayList()) =
        MicrophoneRouteSelector({ opened.add(it); streams[it] }, { logs.add(it) }, { now }, { now += it * 1_000_000 })
    val steady: (Int) -> Int = { Int.MAX_VALUE } // a full 40 ms buffer per read

    val zeros = FakeStream(steady); val signal = FakeStream(steady, 5)
    (selector(mapOf(voice48 to zeros, voice16 to signal, mic48 to FakeStream(steady, 9))).select(routes) as RouteSelection.Chosen).let {
        check(it.route == voice16 && zeros.closed && !signal.closed) { "a zero-filled route is released and the next with signal wins" }
        check(it.initial.isNotEmpty() && it.initial.last() == 5.toShort()) { "samples read while probing are handed on" }
    }
    check(logs.any { "peak=0" in it && "skipped (silent)" in it } && logs.any { "accepted" in it }) { "every probe is logged: $logs" }

    val allZero = routes.associateWith { FakeStream(steady) }
    check(selector(allZero).select(routes) is RouteSelection.Silent && allZero.values.all { it.closed }) { "all zeros is Silent and releases everything" }

    val failing = FakeStream(steady, 3)
    (selector(mapOf(voice48 to null, voice16 to null, mic48 to failing)).select(routes) as RouteSelection.Chosen).let { check(it.route == mic48) { "an open failure moves to the next route" } }

    check(selector(mapOf(voice48 to null, voice16 to null, mic48 to null)).select(routes) is RouteSelection.Unavailable) { "nothing opens: Unavailable" }
    check(selector(routes.associateWith { FakeStream({ 0 }) }).select(routes) is RouteSelection.Unavailable) { "no data at all is Unavailable, not silent" }
    check(selector(mapOf(voice48 to FakeStream({ -1 }), voice16 to FakeStream(steady, 2), mic48 to null)).select(routes).let { it is RouteSelection.Chosen && it.route == voice16 }) { "a read error moves on" }

    val order = ArrayList<CaptureRoute>()
    val cachedHit = selector(routes.associateWith { FakeStream(steady, 4) }, order).select(routes, cached = mic48)
    check(cachedHit is RouteSelection.Chosen && cachedHit.route == mic48 && order == listOf(mic48)) { "the cached route is tried first and kept when it works" }
    order.clear()
    val dropped = selector(mapOf(mic48 to FakeStream(steady), voice48 to FakeStream(steady, 4), voice16 to null), order).select(routes, cached = mic48)
    check(dropped is RouteSelection.Chosen && dropped.route == voice48 && order.take(2) == listOf(mic48, voice48)) { "a cached route that turned silent is dropped and the rest re-probed" }
    // A cached route that proved itself before and starts with 1.6 s of exact zeros (noise gate) is kept; the same stream as a fresh route is skipped.
    val gatedStream = object : RouteStream {
        var reads = 0
        override fun read(buffer: ShortArray): Int { now += 40_000_000; buffer.fill(if (reads++ < 40) 0 else 6, 0, buffer.size); return buffer.size }
        override fun close() = Unit
    }
    val keptGated = selector(mapOf(mic48 to gatedStream)).select(routes, cached = mic48)
    check(keptGated is RouteSelection.Chosen && keptGated.route == mic48) { "a cached route with a noise-gated start is accepted: $keptGated" }
    val freshGated = object : RouteStream {
        var reads = 0
        override fun read(buffer: ShortArray): Int { now += 40_000_000; buffer.fill(if (reads++ < 40) 0 else 6, 0, buffer.size); return buffer.size }
        override fun close() = Unit
    }
    check(selector(mapOf(mic48 to freshGated)).select(listOf(mic48)) !is RouteSelection.Chosen) { "an uncached route with the same start is still skipped" }
    val ids = CaptureSourceIds(7, 6, 1)
    check(CaptureRoutePlan.conversation(ids, 48_000, 16_000).map { it.label + "@" + it.rate } ==
        listOf("VOICE_COMMUNICATION@48000", "VOICE_COMMUNICATION@16000", "VOICE_RECOGNITION@16000", "VOICE_RECOGNITION@48000", "MIC@48000")) { "recognition at 16 kHz comes before recognition at the native rate" }
    check(CaptureRoutePlan.conversation(ids, 16_000, 16_000).size == 3) { "a 16 kHz device has no duplicate routes" }
    check(CaptureRoutePlan.raw(ids, 9, "UNPROCESSED", 48_000, 16_000).map { it.rate } == listOf(48_000, 16_000, 48_000)) { "raw plan" }
    // Onset: everything read while probing, leading zeros and the first signal sample alike, is handed on in order (a plosive onset must not be dropped).
    val onset = object : RouteStream {
        var reads = 0
        override fun read(buffer: ShortArray): Int { now += 40_000_000; val n = buffer.size; buffer.fill(if (reads++ < 3) 0 else (reads * 10).toShort(), 0, n); return n }
        override fun close() = Unit
    }
    (selector(mapOf(voice48 to onset)).select(listOf(voice48)) as RouteSelection.Chosen).let {
        // 48 kHz: 1920 samples per read; three zero reads, then signal; accepted once the 100 ms window holds it (the 4th read).
        check(it.initial.size == 4 * 1920 && it.initial.take(3 * 1920).all { v -> v == 0.toShort() } && it.initial[3 * 1920] == 40.toShort()) { "probe samples are kept whole and in order, size ${it.initial.size}" }
    }

    // Sustained signal, not one sample: a single stray non-zero sample from a faulty driver is not signal; a quiet noise floor is.
    val glitch = object : RouteStream {
        var reads = 0; var closed = false
        override fun read(buffer: ShortArray): Int { now += 40_000_000; buffer.fill(0); if (reads++ == 0) buffer[0] = 9; return buffer.size }
        override fun close() { closed = true }
    }
    check(selector(mapOf(voice48 to glitch)).select(listOf(voice48)) is RouteSelection.Silent && glitch.closed) { "one non-zero sample then zeros is silent" }
    val floor = object : RouteStream {
        override fun read(buffer: ShortArray): Int { now += 40_000_000; for (i in buffer.indices) buffer[i] = (if (i % 7 == 0) 3 else 0).toShort(); return buffer.size }
        override fun close() = Unit
    }
    check(selector(mapOf(voice48 to floor)).select(listOf(voice48)) is RouteSelection.Chosen) { "a quiet noise floor is signal" }
    val short = object : RouteStream { // fewer than 100 ms of samples never decides in favour: more must arrive
        var reads = 0
        override fun read(buffer: ShortArray): Int { now += 40_000_000; buffer.fill(5, 0, 100); return if (reads++ < 20) 100 else 0 }
        override fun close() = Unit
    }
    check(selector(mapOf(voice48 to short)).select(listOf(voice48)) !is RouteSelection.Chosen) { "2000 samples of 48 kHz (42 ms) are not a 100 ms window" }

    // A stop while probing is Stopped (not Silent/Unavailable) and releases the stream.
    run {
        val stream = FakeStream(steady, 0)
        var stopAfterReads = 2
        val result = selector(mapOf(voice48 to stream)).select(routes, null) { stream.reads >= stopAfterReads }
        check(result is RouteSelection.Stopped && stream.closed) { "stop during the probe: $result" }
        stopAfterReads = 0
        check(selector(mapOf(voice48 to FakeStream(steady, 4))).select(routes, null) { true } is RouteSelection.Stopped) { "stopped before the first route" }
    }

    // A refused permission or policy ends the selection (the caller must report it); other failures only skip the route, and a read that throws closes the stream.
    run {
        val deniedOpen = MicrophoneRouteSelector({ throw CaptureUnavailable("Microphone permission is needed.") }, {}, { now }, { now += it * 1_000_000 })
        check(runCatching { deniedOpen.select(routes) }.exceptionOrNull().let { it is CaptureUnavailable && it.message == "Microphone permission is needed." }) { "permission refusal propagates" }
        val policy = MicrophoneRouteSelector({ throw ServiceUnavailable("Off.") }, {}, { now }, { now += it * 1_000_000 })
        check(runCatching { policy.select(routes) }.exceptionOrNull() is ServiceUnavailable) { "service refusal propagates" }
        val broken = object : RouteStream { var closed = false; override fun read(buffer: ShortArray): Int = throw IllegalStateException("released"); override fun close() { closed = true } }
        val next = FakeStream(steady, 4)
        val skipped = MicrophoneRouteSelector({ if (it == voice48) broken else if (it == voice16) null else next }, {}, { now }, { now += it * 1_000_000 }).select(routes)
        check(skipped is RouteSelection.Chosen && skipped.route == mic48 && broken.closed) { "a read exception closes that stream and moves on" }
        val fatalRead = object : RouteStream { var closed = false; override fun read(buffer: ShortArray): Int = throw CaptureUnavailable("revoked"); override fun close() { closed = true } }
        check(runCatching { MicrophoneRouteSelector({ fatalRead }, {}, { now }, { now += it * 1_000_000 }).select(routes) }.exceptionOrNull() is CaptureUnavailable && fatalRead.closed) { "a fatal read error closes the stream and propagates" }
        val wrongOpen = MicrophoneRouteSelector({ if (it == mic48) FakeStream(steady, 4) else throw IllegalArgumentException("bad rate") }, {}, { now }, { now += it * 1_000_000 }).select(routes)
        check(wrongOpen is RouteSelection.Chosen && wrongOpen.route == mic48) { "an ordinary open failure only skips the route" }
    }
    println("Microphone route selector checks passed: zero route skipped, first signal wins, all silent, open failure, no data, read error, cache first and dropped")
}
