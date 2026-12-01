package nodellm.android

import java.io.File

/** Bounded, failure-tolerant reads of Linux sysfs files shared by the CPU readers. */
internal object SysfsFiles {
    fun read(file: File): String? = runCatching {
        file.inputStream().use { input -> val bytes = ByteArray(4097); val count = input.read(bytes); require(count in 1..4096); String(bytes, 0, count, Charsets.US_ASCII).trim() }
    }.getOrNull()

    /** Parses kernel CPU lists such as `0-3,6`; returns null for malformed or oversized ranges. */
    fun cpuList(value: String): Set<Int>? = runCatching {
        require(value.isNotEmpty()); val result = mutableSetOf<Int>()
        for (part in value.split(',')) {
            val range = part.split('-'); require(range.size in 1..2)
            val first = range[0].toInt(); val last = if (range.size == 2) range[1].toInt() else first
            require(first in 0..4095 && last in first..4095); result.addAll(first..last)
        }
        result
    }.getOrNull()
}
