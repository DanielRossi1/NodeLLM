package nodellm.android

import nodellm.core.KvCacheMode

/** Immutable status snapshot: reading it never waits for the inference monitor. Allocations are not RSS. */
internal object NativeMemory {
    fun view(values: LongArray, cache: KvCacheMode): Map<String,Any?> {
        check(values.size==6)
        return mapOf("modelTensorBytes" to values[0],"weightsBufferBytes" to values[1].takeIf { it>=0 },
            "kvBufferBytes" to values[2].takeIf { it>=0 },"computeBufferBytes" to values[3].takeIf { it>=0 },
            "contextSize" to values[4],"cacheInitialized" to (values[5]==1L),"kvCache" to cache.name,
            "source" to "llama.cpp engine buffers; not resident RAM")
    }
}
