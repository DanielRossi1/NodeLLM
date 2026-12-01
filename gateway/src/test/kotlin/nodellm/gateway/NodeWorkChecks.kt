package nodellm.gateway

/** Regression (18 October): background lock decision, pure logic only. */
fun main() {
    fun locks(engineIdle: Boolean = true, toolsBusy: Boolean = false, download: String? = "IDLE", task: String? = "READY", serving: Boolean = false) =
        NodeWork.locks(NodeWork.Signals(engineIdle, toolsBusy, download, task, serving))
    // Nothing running and no server: the phone may sleep fully.
    check(locks() == NodeWork.Locks(cpu = false, wifi = false))
    // The LAN server alone keeps Wi-Fi responsive but never the CPU.
    check(locks(serving = true) == NodeWork.Locks(cpu = false, wifi = true))
    // Each kind of work keeps the CPU awake, independently of the server.
    check(locks(engineIdle = false).cpu && locks(toolsBusy = true).cpu)
    for (state in NodeWork.activeDownloads) check(locks(download = state).cpu) { "download $state" }
    for (state in listOf("IDLE", "PAUSED", "COMPLETED", "FAILED", "CANCELLING", null)) check(!locks(download = state).cpu) { "download $state must not hold the CPU" }
    for (state in NodeWork.activeTasks) check(locks(task = state).cpu) { "model task $state" }
    for (state in listOf("READY", "FAILED", "IDLE", null)) check(!locks(task = state).cpu) { "model task $state must not hold the CPU" }
    // A finished stop (server gone) releases Wi-Fi even if a late download state is still reported.
    check(!locks(download = "PAUSED", serving = false).wifi)
    println("Node work checks passed: CPU only while working, Wi-Fi only while serving, inactive states release")
}
