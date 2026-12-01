package android.app

/** Explicit host stand-in: configured synthetic free and total memory, no Android readings. */
class ActivityManager(var available: Long = 1L shl 30, var total: Long = 2L shl 30) {
    class MemoryInfo { var availMem: Long = 0; var totalMem: Long = 0 }
    fun getMemoryInfo(info: MemoryInfo) { info.availMem = available; info.totalMem = total }
}
