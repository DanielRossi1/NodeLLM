package nodellm.android

import android.content.Context
import nodellm.gateway.SandboxLanguages

/** Persists the master's language switches across restarts; the gateway applies them, this only stores the disabled ids. */
object SandboxLanguageSettings {
    private const val PREFERENCES = "sandbox-languages"
    private const val DISABLED = "disabled"

    fun restore(context: Context) {
        val preferences = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
        SandboxLanguages.restore(preferences.getStringSet(DISABLED, emptySet()).orEmpty())
        SandboxLanguages.onChange = { disabled ->
            preferences.edit().putStringSet(DISABLED, disabled.toSet()).apply()
        }
    }
}
