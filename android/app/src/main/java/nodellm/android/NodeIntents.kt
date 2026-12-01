package nodellm.android

import android.app.PendingIntent
import android.content.Context
import android.content.Intent

/** One way to open the app from a notification: the launcher's own intent, so an existing task comes to the front instead
 *  of stacking a second MainActivity (whose onDestroy then broke the visible one: import, updates, Stop node). */
internal object NodeIntents {
    fun open(context: Context): PendingIntent = PendingIntent.getActivity(context, 0,
        Intent(context, MainActivity::class.java).setAction(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
}
