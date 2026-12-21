package nodellm.gateway

private const val RATE = 1000 // 1 sample = 1 ms

/** Chunk edge padding: the long silent pads of a synthesised chunk shrink to a fixed breath; speech, interior pauses and tiny chunks are untouched. */
fun main() {
    fun chunk(lead: Int, speech: Int, trail: Int, gap: Int = 0) = FloatArray(lead) + FloatArray(speech) { if (it in 100 until 100 + gap) 0f else 0.3f } + FloatArray(trail)
    val padded = chunk(lead = 600, speech = 2000, trail = 650)
    val trimmed = SpeechEdges.trim(padded, RATE)
    check(trimmed.size == SpeechEdges.LEAD_MILLIS + 2000 + SpeechEdges.TRAIL_MILLIS) { "pads cut to the breath, got ${trimmed.size}" }
    check(trimmed.sliceArray(SpeechEdges.LEAD_MILLIS until SpeechEdges.LEAD_MILLIS + 2000).all { it == 0.3f }) { "speech kept intact" }
    val tight = chunk(lead = 10, speech = 500, trail = 20)
    check(SpeechEdges.trim(tight, RATE) === tight) { "a chunk with less padding than the breath is returned as is" }
    val pause = chunk(lead = 400, speech = 1500, trail = 400, gap = 700)
    check(SpeechEdges.trim(pause, RATE).count { it == 0f } >= 700) { "a pause inside the speech survives" }
    val silent = SpeechEdges.trim(FloatArray(5000), RATE)
    check(silent.size == SpeechEdges.LEAD_MILLIS + SpeechEdges.TRAIL_MILLIS && silent.all { it == 0f }) { "a silent chunk becomes one breath: ${silent.size}" }
    check(SpeechEdges.trim(FloatArray(0), RATE).isEmpty()) { "an empty chunk stays empty" }

    val seen = mutableListOf<Int>()
    val player = EdgePlayer(object : PcmPlayer {
        override fun write(samples: FloatArray, sampleRate: Int): Boolean { seen += samples.size; return true }
        override fun finish() {}
        override fun stop() {}
        override fun close() {}
    })
    check(player.write(padded, RATE) && seen == listOf(trimmed.size)) { "the player forwards the trimmed chunk: $seen" }
    println("SpeechEdgesChecks ok")
}
