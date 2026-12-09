package nodellm.gateway

/** A user's own copy of a packaged guide. It replaces the packaged text for that user only; packaged files are never changed. */
class SkillOverrides(private val records: OwnedRecords) {
    /** The user's copies by packaged name. A damaged copy is ignored, so the packaged guide stays available. */
    fun forOwner(owner: String): Map<String, BuiltinSkills.Skill> = records.forOwner(owner).mapNotNull { record ->
        BuiltinSkills.parse(record.key, record.value)?.let { record.key to it } }.toMap()

    fun save(owner: String, name: String, description: String, content: String, now: Long): BuiltinSkills.Skill {
        val text = BuiltinSkills.document(name, description, content)
        val skill = BuiltinSkills.parse(name, text) ?: throw IllegalArgumentException("Description: one line; content: 1 byte to 16 KB of text")
        records.put(owner, name, text, now)
        return skill
    }

    fun reset(owner: String, name: String): Boolean = records.remove(owner, name)
    fun purge(owner: String) = records.purge(owner)

    companion object {
        /** Front matter and 16 KB of content, per copy. */
        val LIMITS = OwnedRecords.Limits(total = 128, perOwner = 32, valueBytes = 17_408)
    }
}
