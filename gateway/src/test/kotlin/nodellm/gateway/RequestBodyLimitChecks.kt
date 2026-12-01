package nodellm.gateway

private const val CHUNK = "/api/attachments/00000000-0000-0000-0000-000000000000/content/0"

/** Regression: the browser uploads raw 1 MiB octet-stream chunks; base64 JSON chunks keep the 128 KiB limit. */
fun main() {
    val raw = "application/octet-stream"
    check(RequestBodyLimits.maximumBytes("PUT", CHUNK, raw) == 1 shl 20) { "raw chunk limit must be the advertised 1 MiB" }
    check(RequestBodyLimits.maximumBytes("PUT", CHUNK, "application/octet-stream; charset=binary") == 1 shl 20)
    check(RequestBodyLimits.maximumBytes("PUT", CHUNK, "application/json") == AttachmentRoutes.CHUNK_BODY_BYTES)
    check(RequestBodyLimits.maximumBytes("PUT", CHUNK, null) == AttachmentRoutes.CHUNK_BODY_BYTES)
    check(RequestBodyLimits.maximumBytes("POST", "/api/jobs", raw) == RequestBodyLimits.DEFAULT_BYTES) { "only chunk PUTs are raw" }
    check(RequestBodyLimits.maximumBytes("POST", "/v1/tokenize", "application/json") == TokenLimits.BODY_BYTES)
    check(RequestBodyLimits.tooLarge(10).status == 413)
    check(AttachmentLimits().chunkBytes == RequestBodyLimits.maximumBytes("PUT", CHUNK, raw)) {
        "advertised chunk size and body limit must agree"
    }
    println("Request body limit checks passed: raw chunks 1 MiB, JSON chunks 128 KiB, other routes unchanged, advertised chunk size matches")
}
