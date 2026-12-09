package nodellm.gateway

import java.util.UUID

/** The skills selected for each saved chat, per owner. A chat keeps its selection when it is reopened. */
class ChatSkillStore(private val records: OwnedRecords) {
    /** The saved selection of [chat], or null when none was saved (the default applies). */
    fun get(owner: String, chat: String): List<String>? = records.get(owner, chat)?.value?.let { value ->
        if (value.isEmpty()) emptyList() else value.split(',') }

    fun put(owner: String, chat: String, names: List<String>, now: Long) {
        require(runCatching { UUID.fromString(chat) }.isSuccess) { "Unknown chat." }
        require(names.all { !it.contains(',') }) { "Invalid skill name" }
        records.put(owner, chat, names.joinToString(","), now)
    }

    fun purge(owner: String) = records.purge(owner)

    companion object {
        val LIMITS = OwnedRecords.Limits(total = 512, perOwner = 128, valueBytes = 4096)
    }
}
