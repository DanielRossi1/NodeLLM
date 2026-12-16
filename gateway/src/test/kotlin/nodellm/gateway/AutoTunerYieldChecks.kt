package nodellm.gateway

import nodellm.core.*

/** A native run stopped by a yield request returns an empty array: the sweep must stop there and keep the current threads. */
private class InterruptedHost(private val interruptAt: Int) : TuningHost {
    var decode = 0; var batch = 0; var benches = 0
    val setCalls = mutableListOf<Pair<Int, Int>>()
    override fun setThreads(decode: Int, batch: Int) { this.decode = decode; this.batch = batch; setCalls += decode to batch }
    override fun bench(promptTokens: Int, decodeTokens: Int): DoubleArray {
        benches++
        if (benches == interruptAt) return DoubleArray(0)
        return doubleArrayOf(promptTokens / 50.0 * 1000, promptTokens.toDouble(), decodeTokens / 6.0 * 1000, decodeTokens.toDouble())
    }
    override fun thermal() = ThermalReading(0, Double.NaN, null)
    override fun coolDown(cpuCelsius: Double, limitCelsius: Double, millis: Long) = error("the interrupted fixture never runs hot")
}

private val topology = CpuTopology(listOf(CpuCluster(null, listOf(0, 1, 2, 3))), 4, true)

fun main() {
    val host = InterruptedHost(interruptAt = 2)
    val outcome = AutoTuner(host, topology, 4, 4, yielding = { false }, clock = { 0L }).run()
    check(outcome.state == TuningState.KEPT && outcome.stopReason == "yielded") { "interrupted sweep keeps values: $outcome" }
    check(host.benches == 2) { "no bench after the interrupted run: ${host.benches}" }
    check(host.setCalls.last() == (4 to 4)) { "current threads restored: ${host.setCalls.last()}" }
    check(outcome.evidence.isEmpty()) { "an interrupted run is not scored: ${outcome.evidence}" }
    println("AutoTuner yield checks passed: an interrupted native run stops the sweep, is not scored and restores the current threads")
}
