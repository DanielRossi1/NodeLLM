package nodellm.android

import nodellm.core.CpuTopologyClassifier
import nodellm.core.ThreadPlanning
import java.io.File

/** Sysfs adapter on a synthetic tree: online ranges, per-CPU max clocks and an unreadable tree. */
fun main() {
    val root = File("build/cpu-topology-fixture").apply { deleteRecursively(); mkdirs() }
    fun write(path: String, text: String) { File(root, path).apply { parentFile.mkdirs(); writeText(text) } }
    write("online", "0-1,4-5\n")
    for ((id, clock) in listOf(0 to 2_400_000, 1 to 2_400_000, 4 to 1_800_000, 5 to 1_800_000)) write("cpu$id/cpufreq/cpuinfo_max_freq", "$clock\n")
    write("cpu2/cpufreq/cpuinfo_max_freq", "9999999") // offline: must not enter the layout
    val source = SysfsCpuFrequencySource(root)
    check(source.cores()?.map { it.id } == listOf(0, 1, 4, 5)) { "Only online CPUs, sorted" }
    val topology = CpuTopologyClassifier.discover(source, 6)
    check(topology.discovered && topology.clusters.map { it.cores } == listOf(listOf(0, 1), listOf(4, 5)))
    check(ThreadPlanning.decodeThreads(topology) == 2) { "LITTLE cluster excluded" }

    write("cpu4/cpufreq/cpuinfo_max_freq", "garbage")
    check(!CpuTopologyClassifier.discover(source, 6).discovered) { "One unreadable clock makes the layout unknown" }
    write("online", "bogus")
    check(source.cores() == null && !CpuTopologyClassifier.discover(source, 6).discovered)
    check(SysfsCpuFrequencySource(File(root, "missing")).cores() == null)
    check(CpuReadings(root).snapshot().isNotEmpty()) { "Shared sysfs helpers keep CPU readings working" }
    // cpufreq missing (restrictive policy) but cpu_capacity readable: the capacity source classifies the layout.
    write("online", "0-3\n")
    for (id in 0..3) File(root, "cpu$id/cpufreq").deleteRecursively()
    for ((id, capacity) in listOf(0 to 1024, 1 to 1024, 2 to 410, 3 to 410)) write("cpu$id/cpu_capacity", "$capacity\n")
    val viaCapacity = CpuTopologyClassifier.discover(source, 4)
    check(viaCapacity.discovered && viaCapacity.clusters.map { it.cores } == listOf(listOf(0, 1), listOf(2, 3)) && viaCapacity.clusters[0].capacity == 1024)
    root.deleteRecursively()
    println("CPU topology adapter passed: online mask, per-CPU clocks, unknown fallback on unreadable sysfs")
}
