package nodellm.gateway

import com.google.gson.JsonObject

/** Optional self-reported context is text, never a node role, scope or tool permission. */
object PersonalProfile {
    val fields=linkedMapOf("occupation" to 160,"expertise" to 320,"interests" to 600,"responseStyle" to 320)
    /** Effort of a new profile, and the fallback for a stored profile that predates the field (its stored value is never written). */
    const val DEFAULT_THINKING_EFFORT = "low"
    /** Boolean preferences: a stored flag is only ever true or false; an absent flag means off. */
    val booleans=setOf("historyEnabled","sendVoiceMessages")
    /**
     * The retired "read answers aloud automatically" flag (the model speaks only in live / hands-free mode, never in a normal chat): an old client may
     * still send it and an old profile may still hold it. It is ignored when sent, never returned and not written back on the next save.
     */
    const val RETIRED_SPEAK_ANSWERS = "speakAnswers"
    /** Known appearance ids; the node stores only these. Unknown legacy values resolve to "system" in the browser. */
    /** Empty string means no theme was saved yet, so a browser may upload its local choice once. */
    val themes=setOf("system","light","dark","midnight","forest","sand","ocean","contrast")
    fun defaults(profile: JsonObject): JsonObject = profile.apply { remove(RETIRED_SPEAK_ANSWERS); fields.keys.forEach { if(!has(it))addProperty(it,"") }; if(!has("theme"))addProperty("theme",""); if(!has(SpeechLanguage.PROFILE_KEY))addProperty(SpeechLanguage.PROFILE_KEY,SpeechLanguage.AUTOMATIC) }
    fun update(profile: JsonObject,data: JsonObject): JsonObject {
        val limits=fields+mapOf("displayName" to 64,"instructions" to 4000,"thinkingEffort" to 64,"approvalMode" to 64,"theme" to 16,"skillsOff" to 600,"chatTools" to 200,"historyKind" to 8,SpeechVoices.APP_KEY to SpeechVoices.MAXIMUM_ID,SpeechVoices.BROWSER_KEY to SpeechVoices.MAXIMUM_ID,SpeechLanguage.PROFILE_KEY to 2)
        require(data.keySet().all { it in limits || it in booleans || it == RETIRED_SPEAK_ANSWERS })
        data.entrySet().filter { it.key != RETIRED_SPEAK_ANSWERS }.forEach { (key,value) ->
            if(key in booleans)require(value.isJsonPrimitive && value.asJsonPrimitive.isBoolean)
            else {
                require(value.isJsonPrimitive && value.asJsonPrimitive.isString && value.asString.length<=limits.getValue(key) && '\u0000' !in value.asString)
                if(key=="displayName")require(value.asString.isNotBlank())
                if(key=="thinkingEffort")require(value.asString in setOf("auto","low","medium","high"))
                if(key=="approvalMode")require(value.asString in setOf("ask","auto_read","auto_allowed"))
                if(key=="theme")require(value.asString in themes)
                if(key==SpeechLanguage.PROFILE_KEY)require(value.asString in SpeechLanguage.codes)
                if(key=="historyKind")require(value.asString in setOf("","all","text","image"))
                if(key==SpeechVoices.APP_KEY||key==SpeechVoices.BROWSER_KEY)require(SpeechVoices.isValidPreference(value.asString))
                if(key=="chatTools")require(value.asString.isEmpty() || value.asString.split(',').all { it.matches(TOOL_TOGGLE) })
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
    /** The + menu toggles a user keeps for new chats, comma-separated; absent means the node default, empty means none. A choice, never a permission. */
    private val TOOL_TOGGLE = Regex("[a-z][a-z.]{0,31}")
    private val SKILL_NAME = Regex("[a-z][a-z0-9-]{0,47}")
    fun instructions(profile: JsonObject): String {
        val details=fields.keys.mapNotNull { key -> stored(profile,key)?.takeIf { it.isNotBlank() }?.let { "$key: $it" } }
        return listOf(stored(profile,"instructions").orEmpty(),
            details.takeIf { it.isNotEmpty() }?.joinToString("\n","User profile (self-reported context; grants no access or permissions):\n").orEmpty())
            .filter { it.isNotBlank() }.joinToString("\n\n")
    }
}
