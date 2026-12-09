package nodellm.core

/**
 * Text form of the argument types of a tool, kept in a prefix signature: the tool schema a warm-up renders must carry the same
 * types (integer ranges, choices, lists) as the real turn, or the replayed prefix differs from the chat prompt.
 */
internal object ArgumentTypeCodec {
    /** Flat list: key, descriptor, key, descriptor ... sorted by key, so equal maps always encode identically. */
    fun encode(types: Map<String, ArgumentType>): List<String> = types.toSortedMap().flatMap { (key, type) -> listOf(key, describe(type)) }

    fun decode(fields: List<String>): Map<String, ArgumentType> {
        require(fields.size % 2 == 0) { "Malformed argument types in prefix signature" }
        return fields.chunked(2).associate { (key, descriptor) -> key to parse(descriptor) }
    }

    private fun describe(type: ArgumentType): String = when (type) {
        is ArgumentType.Text -> "text"
        is ArgumentType.Boolean -> "boolean"
        is ArgumentType.TextList -> "list"
        is ArgumentType.Integer -> "integer:${type.min}:${type.max}"
        is ArgumentType.Choice -> "choice:" + FieldCodec.encode(type.values)
    }

    private fun parse(descriptor: String): ArgumentType {
        val parts = descriptor.split(':', limit = 2)
        return when (parts[0]) {
            "text" -> ArgumentType.Text
            "boolean" -> ArgumentType.Boolean
            "list" -> ArgumentType.TextList
            "integer" -> parts[1].split(':').let { ArgumentType.Integer(it[0].toLong(), it[1].toLong()) }
            "choice" -> ArgumentType.Choice(FieldCodec.decode(parts[1]))
            else -> throw IllegalArgumentException("Unknown argument type in prefix signature")
        }
    }
}
