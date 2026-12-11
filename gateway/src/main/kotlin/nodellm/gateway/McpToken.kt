package nodellm.gateway

/** Bearer token rules shared by the registry and the secret vault: 8–512 printable ASCII characters, no spaces. */
internal object McpToken {
    /** The trimmed token to store, or null when the input is blank (an explicit clear); anything else invalid throws a specific error. */
    fun parse(raw: String): String? {
        val token = raw.trim()
        if (token.isEmpty()) return null
        require(token.length in 8..512) { "MCP token must be 8–512 characters (got ${token.length}). Leave it empty to remove the token." }
        require(token.all { it.code in 33..126 }) { "MCP token may contain only printable characters without spaces." }
        return token
    }
}
