package nodellm.gateway

/**
 * GBNF for JSON, written for this project (the structure follows the usual JSON grammar, no text is copied).
 * Every rule name starts with `j-` so it cannot collide with the runtime's thought-prefix rules.
 * Bodies must define `answer` as their root value.
 */
object JsonGrammar {
    /** Rules shared by every body: whitespace, string characters, bounded numbers. */
    const val HEADER = """
j-ws ::= [ \t\n\r]{0,16}
j-hex ::= [0-9a-fA-F]
j-char ::= [^"\\\x00-\x1f] | "\\" (["\\/bfnrt] | "u" j-hex j-hex j-hex j-hex)
j-string ::= "\"" j-char* "\""
j-number ::= "-"? ("0" | [1-9] [0-9]{0,15}) ("." [0-9]{1,15})? ([eE] [-+]? [0-9]{1,3})?
j-integer ::= "-"? ("0" | [1-9] [0-9]{0,15})
"""

    /** `response_format: {type: "json_object"}`: any JSON object, nested values included. */
    private const val OBJECT_RULES = """
answer ::= j-object
j-object ::= "{" j-ws (j-member (j-ws "," j-ws j-member)*)? j-ws "}"
j-member ::= j-string j-ws ":" j-ws j-value
j-value ::= j-object | j-array | j-string | j-number | "true" | "false" | "null"
j-array ::= "[" j-ws (j-value (j-ws "," j-ws j-value)*)? j-ws "]"
"""

    fun anyObject(): String = OBJECT_RULES + HEADER
}
