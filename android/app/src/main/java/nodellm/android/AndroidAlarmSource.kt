package nodellm.android

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.AlarmClock
import java.time.DayOfWeek
import nodellm.gateway.AlarmRequest
import nodellm.gateway.AlarmSource
import nodellm.gateway.BuiltinService
import nodellm.gateway.DismissTarget
import nodellm.gateway.ServiceUnavailable

/**
 * Hands alarm, timer and dismiss requests to the phone's Clock app with EXTRA_SKIP_UI where the Clock app supports it. Each call
 * needs the app visible: Android refuses to start an activity for a background app. The result is only "sent": the Clock app may
 * ask the person to confirm, and no reply comes back. The clock app is looked up by intent, never by package name.
 */
internal class AndroidAlarmSource(
    private val context: Context,
    private val permissions: AndroidServicePermissions,
    private val isVisible: () -> Boolean,
) : AlarmSource {
    override fun setAlarm(request: AlarmRequest) = send(Intent(AlarmClock.ACTION_SET_ALARM)
        .putExtra(AlarmClock.EXTRA_HOUR, request.hour)
        .putExtra(AlarmClock.EXTRA_MINUTES, request.minute)
        .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        .apply {
            request.label?.let { putExtra(AlarmClock.EXTRA_MESSAGE, it) }
            if (request.days.isNotEmpty()) putIntegerArrayListExtra(AlarmClock.EXTRA_DAYS, ArrayList(request.days.map(::calendarDay)))
        })

    override fun setTimer(seconds: Int, label: String?) = send(Intent(AlarmClock.ACTION_SET_TIMER)
        .putExtra(AlarmClock.EXTRA_LENGTH, seconds)
        .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        .apply { label?.let { putExtra(AlarmClock.EXTRA_MESSAGE, it) } })

    override fun dismiss(target: DismissTarget) = send(Intent(AlarmClock.ACTION_DISMISS_ALARM).apply {
        when (target) {
            DismissTarget.NextAlarm -> putExtra(AlarmClock.EXTRA_ALARM_SEARCH_MODE, AlarmClock.ALARM_SEARCH_MODE_NEXT)
            is DismissTarget.AtTime -> {
                putExtra(AlarmClock.EXTRA_ALARM_SEARCH_MODE, AlarmClock.ALARM_SEARCH_MODE_TIME)
                putExtra(AlarmClock.EXTRA_HOUR, target.hour)
                putExtra(AlarmClock.EXTRA_MINUTES, target.minute)
            }
            is DismissTarget.Labeled -> {
                putExtra(AlarmClock.EXTRA_ALARM_SEARCH_MODE, AlarmClock.ALARM_SEARCH_MODE_LABEL)
                putExtra(AlarmClock.EXTRA_MESSAGE, target.label)
            }
        }
    })

    private fun send(intent: Intent) = permissions.guarded(BuiltinService.ALARMS) {
        if (!isVisible()) throw ServiceUnavailable("Open NodeLLM on the phone to set alarms.")
        if (intent.resolveActivity(context.packageManager) == null) throw ServiceUnavailable("No clock app on this phone handles that request.")
        try { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        catch (_: ActivityNotFoundException) { throw ServiceUnavailable("No clock app on this phone handles that request.") }
    }

    /** java.time Monday..Sunday (1..7) as java.util.Calendar day numbers (Sunday 1 .. Saturday 7), as EXTRA_DAYS expects. */
    private fun calendarDay(day: DayOfWeek): Int = day.value % 7 + 1
}
