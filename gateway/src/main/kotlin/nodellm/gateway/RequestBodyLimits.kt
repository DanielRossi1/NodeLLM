package nodellm.gateway

/** Body limit per route, shared by every HTTP adapter so the same request gets the same answer on the host and on the phone. */
object RequestBodyLimits {
    const val DEFAULT_BYTES = 65_536

    /** Chunk bodies: raw octet-stream up to the advertised chunk size, base64 JSON up to the JSON chunk limit. */
    fun maximumBytes(method: String, path: String, contentType: String?): Int = when {
        AttachmentRoutes.isChunk(method, path) ->
            if (AttachmentRoutes.isRawContent(contentType)) AttachmentRoutes.RAW_CHUNK_BYTES else AttachmentRoutes.CHUNK_BODY_BYTES
        AudioPaths.isUpload(method, path) -> AudioLimits.BODY_BYTES
        TokenLimits.isTokenPath(path) -> TokenLimits.BODY_BYTES
        ProjectRoutes.isFileWrite(method, path) -> ProjectLimits.MAX_FILE_RECORD_BYTES
        else -> DEFAULT_BYTES
    }

    fun tooLarge(limit: Int) = Reply.error(413, "BODY_TOO_LARGE", "Request body exceeds the $limit byte limit for this endpoint.")
}
