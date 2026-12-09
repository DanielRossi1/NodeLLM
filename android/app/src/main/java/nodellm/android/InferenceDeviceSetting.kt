package nodellm.android

import android.content.SharedPreferences
import nodellm.core.InferenceDevice

/** Master setting "Inference device" (docs/inference-device.md): CPU by default; applied at the next load. */
object InferenceDeviceSetting {
    private const val KEY = "inference-device"
    fun read(preferences: SharedPreferences): InferenceDevice = InferenceDevice.parse(preferences.getString(KEY, null)) ?: InferenceDevice.CPU
    fun save(preferences: SharedPreferences, device: InferenceDevice) {
        check(preferences.edit().putString(KEY, device.name).commit()) { "Could not save." }
    }
}
