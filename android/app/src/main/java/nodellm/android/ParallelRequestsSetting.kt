package nodellm.android

import android.content.SharedPreferences
import nodellm.core.ParallelSlots

/** Master setting "Parallel requests" (docs/continuous-batching.md): client requests decoded together; applied at the next load. */
object ParallelRequestsSetting {
    private const val KEY = "parallel-requests"
    fun read(preferences: SharedPreferences): Int = preferences.getInt(KEY, 1).coerceIn(1, ParallelSlots.MAXIMUM)
    fun save(preferences: SharedPreferences, value: Int) {
        require(value in 1..ParallelSlots.MAXIMUM)
        check(preferences.edit().putInt(KEY, value).commit()) { "Could not save." }
    }
}
