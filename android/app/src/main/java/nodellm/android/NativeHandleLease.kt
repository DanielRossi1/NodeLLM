package nodellm.android

import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write

/**
 * Lifetime of one native handle. Calls run under the read lock, so [retire] frees the handle only after
 * every call that started on it has returned; [cancel] reaches only a live handle and never a freed one.
 * Retiring first clears the handle, so calls that start later see no model instead of a dangling pointer.
 */
internal class NativeHandleLease(private val cancelNative: (Long) -> Unit, private val freeNative: (Long) -> Unit) {
    private val lock = ReentrantReadWriteLock()
    @Volatile private var handle = 0L

    val isOpen: Boolean get() = handle != 0L

    /** Installs [value] as the live handle; the previous handle must have been retired. */
    fun open(value: Long) {
        check(value != 0L) { "The image engine returned an empty handle." }
        check(handle == 0L) { "An image model is already open." }
        handle = value
    }

    fun <R> use(block: (Long) -> R): R = lock.read {
        val live = handle
        check(live != 0L) { "No image model is loaded." }
        block(live)
    }

    fun cancel() {
        lock.read { handle.takeIf { it != 0L }?.let(cancelNative) }
    }

    /** Clears the handle, interrupts a running call, then frees the native context once no call is inside it. */
    fun retire() {
        val old = handle
        handle = 0L
        if (old == 0L) return
        cancelNative(old)
        lock.write { freeNative(old) }
    }
}
