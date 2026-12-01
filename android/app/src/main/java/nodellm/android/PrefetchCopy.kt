package nodellm.android

/**
 * Last copy of the streaming prefetch counters. Status reads take [value] without waiting for a generation; [refresh]
 * reads the native counters under [lock] when a load or generation has ended.
 */
class PrefetchCopy(private val lock: Any, private val read: () -> Map<String, Any?>) {
    @Volatile var value: Map<String, Any?> = emptyMap()
        private set

    fun refresh() = synchronized(lock) { value = read() }
}
