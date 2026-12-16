package nodellm.android

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.StatFs
import nodellm.gateway.DeviceStatus
import nodellm.gateway.DeviceStatusSource

/**
 * Battery from the sticky battery broadcast and free space in the app data volume. Both are readable without a runtime
 * permission. An unreadable value stays null, so the tool reports it as unknown.
 */
internal class AndroidDeviceStatus(private val context: Context) : DeviceStatusSource {
    override fun read(): DeviceStatus {
        val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val status = battery?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val percent = if (level >= 0 && scale > 0) level * 100 / scale else null
        val charging = if (status < 0) null else status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        val storage = runCatching { StatFs(context.filesDir.path) }.getOrNull()
        return DeviceStatus(percent, charging, storage?.availableBytes, storage?.totalBytes)
    }
}
