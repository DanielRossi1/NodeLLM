package nodellm.gateway

import com.google.gson.JsonElement

/** Skill names chosen in a chat's composer: guide names only, never permissions. Absent means "every skill the node allows". */
internal object SkillSelection {
    const val MAXIMUM = 64
    private val NAME = Regex("[a-z][a-z0-9-]{0,47}")

    /** Null when the field is absent or JSON null; otherwise the distinct names, each one a valid guide name. */
    fun parse(element: JsonElement?): List<String>? {
        if (element == null || element.isJsonNull) return null
        require(element.isJsonArray && element.asJsonArray.size() <= MAXIMUM) { "skills must be a list of at most $MAXIMUM names" }
        return element.asJsonArray.map { value ->
            require(value.isJsonPrimitive && value.asJsonPrimitive.isString && NAME.matches(value.asString)) { "Invalid skill name" }
            value.asString
        }.distinct()
    }
}
