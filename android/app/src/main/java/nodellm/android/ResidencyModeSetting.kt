package nodellm.android

import android.content.SharedPreferences
import nodellm.gateway.SpeechResidencyMode

/** The master's "Keep speech models loaded" choice, stored in the node preferences (Administration). */
object ResidencyModeSetting {
    private const val KEY = "speech-residency"
    fun read(preferences: SharedPreferences): SpeechResidencyMode =
        SpeechResidencyMode.parse(preferences.getString(KEY, null)) ?: SpeechResidencyMode.DEFAULT
    fun save(preferences: SharedPreferences, mode: SpeechResidencyMode) {
        check(preferences.edit().putString(KEY, mode.wire).commit()) { "Could not save." }
    }
}
