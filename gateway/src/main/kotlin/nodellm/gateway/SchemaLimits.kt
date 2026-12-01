package nodellm.gateway

/** Hard limits for client JSON Schemas. Each one is enforced before any grammar is handed to the runtime. */
object SchemaLimits {
    const val MAX_SCHEMA_BYTES = 16_384
    const val MAX_DEPTH = 8
    const val MAX_NODES = 256
    const val MAX_PROPERTIES = 32
    const val MAX_REQUIRED = 32
    const val MAX_ITEMS = 32
    const val MAX_STRING_LENGTH = 256
    const val MAX_ENUM_VALUES = 64
    const val MAX_ENUM_TEXT = 256
    const val MAX_ANY_OF = 4
    const val MAX_RULES = 1_500
    const val MAX_GRAMMAR_BYTES = 65_536
}

/** Client error with a stable API code. Routes map it to HTTP 400 with the message, never a generic refusal. */
class SchemaError(val code: String, message: String) : IllegalArgumentException(message)
