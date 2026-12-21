package nodellm.android

import java.io.File

/** MemAvailable from /proc/meminfo in bytes (the number the native loader plans against), or null when it cannot be read. */
internal fun memAvailable(): Long? = runCatching {
    File("/proc/meminfo").useLines { lines -> lines.first { it.startsWith("MemAvailable:") } }.filter { it.isDigit() }.toLong() * 1024
}.getOrNull()

/** MemTotal from /proc/meminfo in bytes, or null when it cannot be read. */
internal fun memTotal(): Long? = runCatching {
    File("/proc/meminfo").useLines { lines -> lines.first { it.startsWith("MemTotal:") } }.filter { it.isDigit() }.toLong() * 1024
}.getOrNull()
