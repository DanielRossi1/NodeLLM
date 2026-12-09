package nodellm.android

import android.content.SharedPreferences
import nodellm.core.RememberedModel

/** SharedPreferences behind [RememberedModel] and [nodellm.core.LoadMarker]; writes commit before they return. */
class PreferenceStore(private val preferences: SharedPreferences) : RememberedModel.Store {
    override fun read(key: String): String? = preferences.getString(key, null)
    override fun write(key: String, value: String?): Boolean {
        val editor = preferences.edit()
        if (value == null) editor.remove(key) else editor.putString(key, value)
        return editor.commit()
    }
    /** One editor, one commit: the entries become visible together or not at all. */
    override fun writeAll(values: Map<String, String?>): Boolean {
        val editor = preferences.edit()
        values.forEach { (key, value) -> if (value == null) editor.remove(key) else editor.putString(key, value) }
        return editor.commit()
    }
}
