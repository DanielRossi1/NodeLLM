package nodellm.gateway

/** Standard reason phrases of the status codes the gateway sends, for transports whose own status table is incomplete. */
object HttpReasons {
    private val reasons = mapOf(
            200 to "OK", 201 to "Created", 202 to "Accepted", 204 to "No Content", 206 to "Partial Content",
            301 to "Moved Permanently", 304 to "Not Modified",
            400 to "Bad Request", 401 to "Unauthorized", 403 to "Forbidden", 404 to "Not Found", 405 to "Method Not Allowed",
            408 to "Request Timeout", 409 to "Conflict", 410 to "Gone", 411 to "Length Required", 412 to "Precondition Failed",
            413 to "Payload Too Large", 415 to "Unsupported Media Type", 416 to "Range Not Satisfiable", 422 to "Unprocessable Entity",
            423 to "Locked", 429 to "Too Many Requests",
            500 to "Internal Server Error", 501 to "Not Implemented", 502 to "Bad Gateway", 503 to "Service Unavailable",
            504 to "Gateway Timeout", 507 to "Insufficient Storage")

    fun phrase(code: Int): String = reasons[code] ?: when (code / 100) {
        2 -> "Success"; 3 -> "Redirection"; 4 -> "Client Error"; else -> "Server Error"
    }
}
