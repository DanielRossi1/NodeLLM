package nodellm.android

import java.io.File

/** Test only: process major page faults (/proc/self/stat field 12) and MemAvailable (kB) at one instant. */
object ChatProbe {
    fun snapshot(): Map<String, Long> {
        val stat = File("/proc/self/stat").readText().substringAfterLast(')').trim().split(' ')
        val available = File("/proc/meminfo").readLines().first { it.startsWith("MemAvailable:") }.filter { it.isDigit() }.toLong()
        return mapOf("majorFaults" to stat[9].toLong(), "memAvailableKb" to available)
    }
}
