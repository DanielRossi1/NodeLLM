package nodellm.core

import com.google.gson.Gson
import com.google.gson.JsonParser
import java.util.UUID

/**
 * The master's one active speech-to-text model: a library id stored as the record [NAME] in the model namespace
 * (the [RecordStore] port; the phone and the host map it to files). Selecting it loads nothing. A stored id whose record
 * is gone or is not a speech model yields no active model; reads never rewrite the stored value.
 */
class SpeechModelSelection(private val records: RecordStore) {
    private val gson = Gson()

    /** The selected library id, or null when none is selected or the stored value is unreadable. */
    fun activeId(): String? = runCatching {
        val bytes = records.read(NAME)?.takeIf { it.size <= MAX_BYTES } ?: return@runCatching null
        val id = JsonParser.parseString(String(bytes, Charsets.UTF_8)).asJsonObject.get("id")?.takeIf { it.isJsonPrimitive }?.asString
        id?.takeIf { runCatching { UUID.fromString(it) }.isSuccess }
    }.getOrNull()

    /** Stores [id] as the active speech model, or clears the selection when null. Atomic: the previous value stays on failure. */
    fun select(id: String?) {
        require(id == null || runCatching { UUID.fromString(id) }.isSuccess) { "Speech model id must be a UUID" }
        if (id == null) { if (records.exists(NAME)) check(records.delete(NAME)) { "Could not clear the speech model selection" }; return }
        check(records.create()) { "Could not create the model folder" }
        records.writeAtomic(NAME, gson.toJson(mapOf("id" to id)).toByteArray(Charsets.UTF_8), "Could not save the speech model selection")
    }

    companion object {
        const val NAME = "speech-model.json"
        private const val MAX_BYTES = 1024
    }
}
