package nodellm.android

import java.util.concurrent.atomic.AtomicInteger

/** Generation of the page that owns the master channel. Replies and watches from an older generation are dropped. */
class BridgeEpoch {
    private val value = AtomicInteger()
    fun current(): Int = value.get()
    fun advance(): Int = value.incrementAndGet()
    fun isCurrent(generation: Int): Boolean = value.get() == generation
}
