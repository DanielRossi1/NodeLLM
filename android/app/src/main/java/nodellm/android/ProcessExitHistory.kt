package nodellm.android

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import nodellm.core.ExitReason
import nodellm.core.ProcessExit
import nodellm.core.ProcessExitSource

/** This app's recent process exits from ActivityManager (API 30+); null on older systems, where the cause is unknown. */
class ProcessExitHistory(private val context: Context) : ProcessExitSource {
    override fun recent(): List<ProcessExit>? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val manager = context.getSystemService(ActivityManager::class.java)
        return manager.getHistoricalProcessExitReasons(context.packageName, 0, RECENT_EXITS).map {
            ProcessExit(it.timestamp, ExitReason.fromPlatform(it.reason, it.importance))
        }
    }

    private companion object {
        /** Enough to cover the exit that ended a load, since only the newest exits can match one. */
        const val RECENT_EXITS = 5
    }
}
