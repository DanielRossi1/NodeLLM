package nodellm.android

/** Instrumented measurements only: forces how a streamed load places its weights (native/placement.hpp). 0 = automatic, 2 = PLAIN_MMAP, 3 = block streaming, 4 = PLAIN_MMAP read ahead at load. */
internal object PlacementOverride {
    @Volatile var mode: Int = 0
}
