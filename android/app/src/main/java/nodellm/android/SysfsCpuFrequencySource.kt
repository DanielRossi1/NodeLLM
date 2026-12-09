package nodellm.android

import nodellm.core.CpuCore
import nodellm.core.CpuFrequencySource
import java.io.File

/** Online CPUs with cpuinfo_max_freq and, as a second source, cpu_capacity from sysfs. A missing online mask yields null (unknown layout). */
class SysfsCpuFrequencySource(private val directory: File = File("/sys/devices/system/cpu")) : CpuFrequencySource {
    override fun cores(): List<CpuCore>? {
        val online = SysfsFiles.read(File(directory, "online"))?.let(SysfsFiles::cpuList) ?: return null
        return online.sorted().take(256).map { id ->
            CpuCore(id, SysfsFiles.read(File(directory, "cpu$id/cpufreq/cpuinfo_max_freq"))?.toLongOrNull(),
                SysfsFiles.read(File(directory, "cpu$id/cpu_capacity"))?.toIntOrNull())
        }
    }
}
