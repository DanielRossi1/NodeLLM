package nodellm.android

import java.io.File

/** Read-only Linux CPU topology/clocks; paths stay in the Android adapter. No per-core load inference. */
class CpuReadings(private val directory: File = File("/sys/devices/system/cpu")) {
    fun snapshot(): List<Map<String,Any?>> {
        val online=SysfsFiles.read(File(directory,"online"))?.let(SysfsFiles::cpuList)
        return directory.listFiles().orEmpty().mapNotNull { file ->
            file.name.removePrefix("cpu").toIntOrNull()?.takeIf { file.isDirectory && file.name=="cpu$it" && it>=0 }?.let { it to file }
        }.sortedBy { it.first }.take(256).map { (id,folder) ->
            val local=SysfsFiles.read(File(folder,"online"))?.let { when(it) { "1"->true;"0"->false;else->null } }
            val frequency=listOf("scaling_cur_freq","cpuinfo_cur_freq").firstNotNullOfOrNull { name ->
                SysfsFiles.read(File(folder,"cpufreq/$name"))?.toLongOrNull()?.takeIf { it>0 }
            }
            mapOf("id" to id,"online" to (online?.contains(id) ?: local),"frequencyKHz" to frequency)
        }
    }
}
