package nodellm.android

import android.os.Process
import java.util.concurrent.ThreadFactory

/** Thread priorities of the node: housekeeping runs behind the decode thread, which runs at display priority. */
object BackgroundThreads {
    /** Factory for daemon threads that lower their own priority before running [Runnable.run]. */
    fun factory(name: String): ThreadFactory = ThreadFactory { task ->
        Thread({ lower(); task.run() }, name).apply { isDaemon = true }
    }

    /** The calling thread yields to the decode and UI threads (notifications, locks, download journal). */
    fun lower() { runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND) } }

    /** Raises the calling thread for the duration of [block] and restores the previous priority; a refused change never fails the work. */
    fun <T> asDecodeThread(block: () -> T): T {
        val previous = runCatching { Process.getThreadPriority(Process.myTid()) }.getOrNull()
        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY) }
        try { return block() } finally { previous?.let { runCatching { Process.setThreadPriority(it) } } }
    }
}
