package nodellm.gateway

/** The platform's audio source ids the route plans choose from (Android's MediaRecorder.AudioSource values). */
data class CaptureSourceIds(val communication: Int, val recognition: Int, val mic: Int)

/**
 * The order in which microphone routes are probed, best first, for a device whose native rate is [nativeRate] and whose output rate is
 * [targetRate]. Each source is offered at the target rate first where that avoids resampling entirely, then at the native rate (which
 * [PcmDownsampler] converts). Duplicates are removed. A probe only accepts a route that delivers a non-zero sample.
 */
object CaptureRoutePlan {
    /** Hands-free and speech input: the echo-controlled source, then the recognition source, then the plain microphone. */
    fun conversation(ids: CaptureSourceIds, nativeRate: Int, targetRate: Int): List<CaptureRoute> = distinct(
        CaptureRoute(ids.communication, nativeRate, "VOICE_COMMUNICATION"),
        CaptureRoute(ids.communication, targetRate, "VOICE_COMMUNICATION"),
        CaptureRoute(ids.recognition, targetRate, "VOICE_RECOGNITION"),
        CaptureRoute(ids.recognition, nativeRate, "VOICE_RECOGNITION"),
        CaptureRoute(ids.mic, nativeRate, "MIC"))

    /** Unprocessed capture ([rawSource] named [rawName]) at the native then the target rate, then the plain microphone. */
    fun raw(ids: CaptureSourceIds, rawSource: Int, rawName: String, nativeRate: Int, targetRate: Int): List<CaptureRoute> = distinct(
        CaptureRoute(rawSource, nativeRate, rawName), CaptureRoute(rawSource, targetRate, rawName), CaptureRoute(ids.mic, nativeRate, "MIC"))

    private fun distinct(vararg routes: CaptureRoute): List<CaptureRoute> = routes.distinctBy { it.source to it.rate }
}
