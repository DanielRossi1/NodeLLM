package nodellm.android

import java.io.File

fun main() {
    val root=File("build/status-hardware/cpu-fixture").apply { deleteRecursively();mkdirs() }
    fun write(path:String,text:String) { File(root,path).apply { parentFile.mkdirs();writeText(text) } }
    write("online","0,2-3,10")
    write("cpu0/cpufreq/scaling_cur_freq","691200\n")
    write("cpu2/cpufreq/scaling_cur_freq","bad");write("cpu2/cpufreq/cpuinfo_cur_freq","2400000")
    write("cpu3/online","0");write("cpu3/cpufreq/scaling_cur_freq","-1")
    write("cpu10/online","1");write("cpufreq/scaling_cur_freq","100");write("cpu_boost/online","1")
    val probe=CpuReadings(root);val cores=probe.snapshot()
    check(cores.map { it["id"] }==listOf(0,2,3,10)) { "Discover real CPU IDs and sort numerically" }
    check(cores[0]["frequencyKHz"]==691200L && cores[1]["frequencyKHz"]==2400000L)
    check(cores[2]["frequencyKHz"]==null && cores.all { it["online"]==true })
    write("online","invalid");check(probe.snapshot().map { it["online"] }==listOf(null,null,false,true))
    write("online","0-999999999");check(probe.snapshot()[0]["online"]==null)
    write("cpu0/cpufreq/scaling_cur_freq","1".repeat(4097));check(probe.snapshot()[0]["frequencyKHz"]==null)
    check(CpuReadings(File(root,"missing")).snapshot().isEmpty())
    root.deleteRecursively()
    println("CPU readings passed: sparse/numeric discovery, bounded online ranges, clock fallback and explicit unknown values")
}
