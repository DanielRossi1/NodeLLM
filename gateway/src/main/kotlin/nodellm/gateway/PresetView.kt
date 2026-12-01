package nodellm.gateway

import com.google.gson.Gson
import com.google.gson.JsonObject

/** The stored preset as the editor reads it, plus the performance-core count for the manual-thread warning. */
internal object PresetView {
    private val gson = Gson()

    fun of(preset: nodellm.core.ModelPreset, performanceCores: Int?): JsonObject = gson.toJsonTree(preset).asJsonObject.apply {
        if (performanceCores != null) addProperty("performanceCores", performanceCores)
    }
}
