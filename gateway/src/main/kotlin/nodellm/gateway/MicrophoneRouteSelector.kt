package nodellm.gateway

/** One way to read the microphone: the platform audio [source] id at [rate] Hz, named [label] for logs and the `ready` extras. */
data class CaptureRoute(val source: Int, val rate: Int, val label: String)

/** An open, started microphone stream. [read] never blocks: samples read, 0 when none yet, negative on error. */
interface RouteStream : AutoCloseable {
    fun read(buffer: ShortArray): Int
}

/** Platform port: opens and starts [route], or null when the platform refuses it. */
fun interface RouteOpener {
    fun open(route: CaptureRoute): RouteStream?
}

/** The outcome of [MicrophoneRouteSelector.select]. */
sealed interface RouteSelection {
    /** [stream] is open and delivered signal; [initial] is everything read while probing (leading zeros included), to be fed on. */
    class Chosen(val route: CaptureRoute, val stream: RouteStream, val initial: ShortArray) : RouteSelection
    /** Some route delivered only digital silence and none delivered signal (privacy switch, or a driver that fakes zeros). */
    class Silent(val tried: List<String>) : RouteSelection
    /** No route could be opened or read. */
    class Unavailable(val tried: List<String>) : RouteSelection
    /** The capture was stopped while probing: nothing is known about the routes, so nothing must be remembered or forgotten. */
    data object Stopped : RouteSelection
}

/**
 * Picks the microphone route that really delivers audio. Some audio drivers accept a stream, report "recording" and hand back
 * zero-filled buffers, so a route is accepted only on sustained signal: at least [signalMillis] of samples of which at least
 * [minNonZero] are non-zero and the peak reaches [minPeak] (a single stray non-zero sample from a faulty driver is not signal, a quiet
 * room's noise floor is). A route without that for [silentMillis], or with no data for [noDataMillis], is released and the next
 * one is tried. A stop while probing ends with [RouteSelection.Stopped]. [CaptureUnavailable] and [ServiceUnavailable] (permission,
 * policy) propagate out of [select]; any other failure of one route only skips it, and its stream is always closed. [cached] (the route that worked last in this process) is tried first but is probed like any other, so a route that
 * turned silent is dropped, but it gets the longer [cachedSilentMillis] before that verdict: a route that worked before and starts with exact zeros is usually a noise-gated microphone waiting for sound, not a dead one. Time and sleeping are injected so the checks need no real waiting.
 */
class MicrophoneRouteSelector(
    private val opener: RouteOpener,
    private val log: (String) -> Unit = {},
    private val clock: () -> Long = System::nanoTime,
    private val sleep: (Long) -> Unit = { Thread.sleep(it) },
    private val silentMillis: Long = 600,
    private val cachedSilentMillis: Long = 3_000,
    private val noDataMillis: Long = 1_500,
    private val pollMillis: Long = 20,
    private val signalMillis: Long = 100,
    private val minNonZero: Int = 16,
    private val minPeak: Int = 2,
) {
    fun select(routes: List<CaptureRoute>, cached: CaptureRoute? = null, stopped: () -> Boolean = { false }): RouteSelection {
        val ordered = if (cached != null && cached in routes) listOf(cached) + routes.filter { it != cached } else routes
        val tried = ArrayList<String>()
        for (route in ordered) {
            if (stopped()) break
            val stream = try { opener.open(route) } catch (error: RuntimeException) { if (fatal(error)) throw error else null }
            if (stream == null) { log("route ${route.label}@${route.rate}: not opened"); tried.add("${route.label}@${route.rate}:closed"); continue }
            val probe = try { probe(route, stream, stopped, if (route == cached) cachedSilentMillis else silentMillis) } catch (error: RuntimeException) {
                runCatching { stream.close() }
                if (fatal(error)) throw error
                log("route ${route.label}@${route.rate}: read failed (${error.javaClass.simpleName})")
                tried.add("${route.label}@${route.rate}:error"); continue
            }
            if (probe.accepted) return RouteSelection.Chosen(route, stream, probe.samples)
            runCatching { stream.close() }
            tried.add("${route.label}@${route.rate}:${probe.reason}")
        }
        return when {
            stopped() -> RouteSelection.Stopped
            tried.any { it.endsWith(":silent") } -> RouteSelection.Silent(tried)
            else -> RouteSelection.Unavailable(tried)
        }
    }

    /** Failures that end the whole selection (the microphone is not allowed), as opposed to one route that misbehaves. */
    private fun fatal(error: RuntimeException) = error is CaptureUnavailable || error is ServiceUnavailable

    private class Probe(val accepted: Boolean, val reason: String, val samples: ShortArray)

    private fun probe(route: CaptureRoute, stream: RouteStream, stopped: () -> Boolean, silentLimit: Long): Probe {
        val buffer = ShortArray(maxOf(route.rate / 25, 1))
        val collected = ArrayList<ShortArray>()
        var frames = 0; var peak = 0; var nonZero = 0
        val minFrames = route.rate.toLong() * signalMillis / 1_000
        val start = clock()
        var firstData = -1L
        fun elapsedMillis() = (clock() - start) / 1_000_000
        while (!stopped()) {
            val read = stream.read(buffer)
            if (read < 0) return finish(route, false, "error", frames, peak, collected)
            if (read > 0) {
                if (firstData < 0) firstData = elapsedMillis()
                frames += read
                collected.add(buffer.copyOf(read))
                for (i in 0 until read) { val value = kotlin.math.abs(buffer[i].toInt()); if (value != 0) nonZero++; peak = maxOf(peak, value) }
                if (frames >= minFrames && nonZero >= minNonZero && peak >= minPeak) return finish(route, true, "signal", frames, peak, collected)
                if (elapsedMillis() - firstData >= silentLimit) return finish(route, false, "silent", frames, peak, collected)
            } else {
                if (elapsedMillis() >= noDataMillis) return finish(route, false, "nodata", frames, peak, collected)
                sleep(pollMillis)
            }
        }
        return finish(route, false, "stopped", frames, peak, collected)
    }

    private fun finish(route: CaptureRoute, accepted: Boolean, reason: String, frames: Int, peak: Int, parts: List<ShortArray>): Probe {
        log("route ${route.label}@${route.rate}: frames=$frames peak=$peak ${if (accepted) "accepted" else "skipped ($reason)"}")
        val all = ShortArray(parts.sumOf { it.size }); var at = 0
        for (part in parts) { part.copyInto(all, at); at += part.size }
        return Probe(accepted, reason, all)
    }
}
