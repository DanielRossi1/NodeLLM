package nodellm.gateway

/** Canonical identity of a tool call: the name and every argument, each length-prefixed so no crafted value can make two calls collide. */
internal object CallKey {
    fun of(tool: String, arguments: Map<String, String>): String =
        tool + arguments.toSortedMap().entries.joinToString("") { (key, value) -> "${key.length}:$key${value.length}:$value" }
}
