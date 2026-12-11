package nodellm.gateway

/** A computed value reused for [ttlMillis]; a failed computation is never cached. Thread-safe, clock injectable for tests. */
class TtlValue<T : Any>(private val ttlMillis: Long, private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
                        private val compute: () -> T) {
    private var value: T? = null
    private var computedAt = 0L
    @Synchronized fun get(): T {
        val now = clock()
        value?.takeIf { now - computedAt in 0 until ttlMillis }?.let { return it }
        return compute().also { value = it; computedAt = now }
    }
}

/** Bounded cache of immutable bytes keyed by path (APK assets are versioned with the app); oversized entries are served uncached. */
class AssetCache(private val maximumBytes: Int = 8 * 1024 * 1024, private val maximumEntryBytes: Int = 2 * 1024 * 1024) {
    private val entries = LinkedHashMap<String, ByteArray>(16, 0.75f, true)
    private var total = 0
    @Synchronized fun get(key: String): ByteArray? = entries[key]
    @Synchronized fun put(key: String, bytes: ByteArray) {
        if (bytes.size > maximumEntryBytes || entries.containsKey(key)) return
        entries[key] = bytes; total += bytes.size
        val oldest = entries.entries.iterator()
        while (total > maximumBytes && oldest.hasNext()) { total -= oldest.next().value.size; oldest.remove() }
    }
    /** Cached bytes, or [load] once and remember them. */
    fun read(key: String, load: () -> ByteArray): ByteArray = get(key) ?: load().also { put(key, it) }
}
