package nodellm.gateway

/** Limits of the token endpoints. The HTTP layer reads bodies up to [BODY_BYTES] for these paths only. */
object TokenLimits {
    const val BODY_BYTES = 1 shl 20
    const val CONTENT_BYTES = 256 * 1024
    const val TOKENS = 32_768
    const val TIMEOUT_MILLIS = 30_000L
    private val paths = setOf("/v1/tokenize", "/v1/detokenize", "/v1/messages/count_tokens", "/api/tokens/count")
    fun isTokenPath(path: String) = path in paths
}
