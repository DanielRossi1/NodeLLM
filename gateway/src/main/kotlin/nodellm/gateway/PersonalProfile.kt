package nodellm.gateway

import com.google.gson.JsonObject

/** Optional self-reported context is text, never a node role, scope or tool permission. */
object PersonalProfile {
    val fields=linkedMapOf("occupation" to 160,"expertise" to 320,"interests" to 600,"responseStyle" to 320)
    /** Effort of a new profile, and the fallback for a stored profile that predates the field (its stored value is never written). */
    const val DEFAULT_THINKING_EFFORT = "low"
    /** Known appearance ids; the node stores only these. Unknown legacy values resolve to "system" in the browser. */
    /** Empty string means no theme was saved yet, so a browser may upload its local choice once. */
    val themes=setOf("system","light","dark","midnight","forest","sand","ocean","contrast")
    fun defaults(profile: JsonObject): JsonObject = profile.apply { fields.keys.forEach { if(!has(it))addProperty(it,"") }; if(!has("theme"))addProperty("theme","") }
    fun update(profile: JsonObject,data: JsonObject): JsonObject {
        val limits=fields+mapOf("displayName" to 64,"instructions" to 4000,"thinkingEffort" to 64,"approvalMode" to 64,"theme" to 16,"skillsOff" to 600,"historyKind" to 8)
        require(data.keySet().all { it in limits || it=="historyEnabled" })
        data.entrySet().forEach { (key,value) ->
            if(key=="historyEnabled")require(value.isJsonPrimitive && value.asJsonPrimitive.isBoolean)
            else {
                require(value.isJsonPrimitive && value.asJsonPrimitive.isString && value.asString.length<=limits.getValue(key) && '\u0000' !in value.asString)
                if(key=="displayName")require(value.asString.isNotBlank())
                if(key=="thinkingEffort")require(value.asString in setOf("auto","low","medium","high"))
                if(key=="approvalMode")require(value.asString in setOf("ask","auto_read","auto_allowed"))
                if(key=="theme")require(value.asString in themes)
                if(key=="historyKind")require(value.asString in setOf("","all","text","image"))
                if(key=="skillsOff")require(value.asString.isEmpty() || value.asString.split(',').all { it.matches(SKILL_NAME) })
            }
            profile.add(key,value)
        }
        return defaults(profile)
    }
    val efforts=setOf("auto","low","medium","high")
    /** A stored text value, or null when the key is missing, JSON null or not a string (a damaged or legacy profile). */
    fun stored(profile: JsonObject, key: String): String? = profile.get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
    /** The stored thinking effort when it is an allowed value; anything else falls back to the new-profile default. */
    fun effort(profile: JsonObject): String = stored(profile,"thinkingEffort")?.takeIf { it in efforts } ?: DEFAULT_THINKING_EFFORT
    /** Guides the user left off by default: new chats start without them. Stored as comma-separated names. */
    fun skillsOff(profile: JsonObject): Set<String> = stored(profile, "skillsOff").orEmpty().split(',').filter { it.matches(SKILL_NAME) }.toSet()
    private val SKILL_NAME = Regex("[a-z][a-z0-9-]{0,47}")
    fun instructions(profile: JsonObject): String {
        val details=fields.keys.mapNotNull { key -> stored(profile,key)?.takeIf { it.isNotBlank() }?.let { "$key: $it" } }
        return listOf(stored(profile,"instructions").orEmpty(),
            details.takeIf { it.isNotEmpty() }?.joinToString("\n","User profile (self-reported context; grants no access or permissions):\n").orEmpty())
            .filter { it.isNotBlank() }.joinToString("\n\n")
    }
}
