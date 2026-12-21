package nodellm.android

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import nodellm.gateway.BuiltinService
import nodellm.gateway.ServicePermissionDenied
import nodellm.gateway.ServicePermissions

/**
 * Android runtime permissions of the built-in service bridges. They are requested only when the owner turns a service on
 * (MainActivity). Every read checks them again, so a permission revoked in system settings answers "not granted", not a crash.
 */
internal class AndroidServicePermissions(private val context: Context) : ServicePermissions {
    override fun granted(service: BuiltinService): Boolean = missing(service).isEmpty()

    /** The permissions of [service] that Android has not granted; empty when the service can be read. */
    fun missing(service: BuiltinService): List<String> =
        permissionsOf(service).filter { context.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }

    /** One read of [service]: a missing permission, or a refusal by the provider, becomes [ServicePermissionDenied]. */
    fun <T> guarded(service: BuiltinService, read: () -> T): T {
        if (!granted(service)) throw ServicePermissionDenied()
        try { return read() } catch (_: SecurityException) { throw ServicePermissionDenied() }
    }

    companion object {
        /** Network status needs only ACCESS_NETWORK_STATE, a normal permission: it is granted at install and shows no prompt. Calendar writing reads the calendar list first, so it needs both calendar permissions. */
        fun permissionsOf(service: BuiltinService): List<String> = when (service) {
            BuiltinService.CALENDAR -> listOf(Manifest.permission.READ_CALENDAR)
            BuiltinService.CONTACTS -> listOf(Manifest.permission.READ_CONTACTS)
            BuiltinService.LOCATION -> listOf(Manifest.permission.ACCESS_COARSE_LOCATION)
            BuiltinService.NETWORK -> listOf(Manifest.permission.ACCESS_NETWORK_STATE)
            BuiltinService.MICROPHONE -> listOf(Manifest.permission.RECORD_AUDIO)
            BuiltinService.SENSORS -> emptyList()
            BuiltinService.CAMERA -> listOf(Manifest.permission.CAMERA)
            BuiltinService.CALENDAR_WRITE -> listOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)
            BuiltinService.ALARMS -> listOf(SET_ALARM)
            // The draft opens the messaging app by intent: no SMS permission is declared or requested.
            BuiltinService.SMS -> emptyList()
        }

        /** Normal permission of the Clock app's alarm API: granted at install, so the switch needs no prompt. */
        const val SET_ALARM = "com.android.alarm.permission.SET_ALARM"
    }
}
