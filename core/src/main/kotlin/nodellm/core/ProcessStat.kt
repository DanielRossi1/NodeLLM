package nodellm.core

/** Parsers for /proc text. Values are measured by the kernel; this object only reads them. */
object ProcessStat {
    /**
     * Major page faults (field 12 of /proc/self/stat). The command name may contain spaces and parentheses,
     * so fields are counted after the last ')': the state is field 3 and majflt is the tenth token after it.
     */
    fun majorFaults(stat: String): Long? {
        val tail = stat.substringAfterLast(')', missingDelimiterValue = "").trim()
        val fields = tail.split(' ')
        return fields.getOrNull(9)?.toLongOrNull()?.takeIf { it >= 0 }
    }
}
