package nodellm.gateway

class Gateway {
    companion object { fun credential(authorization: String?, key: String?) = authorization ?: key }
    fun rejection(credential: String?): Reply? = if (credential == "Bearer ok") null else Reply.error(401, "UNAUTHORIZED", "Key required.")
    fun preflight(method: String, path: String, credential: String?): Reply? = rejection(credential)
    fun dispatch(method: String, path: String, credential: String?, type: String?, body: ByteArray, preflighted: Boolean = false, connected: () -> Boolean = { true }): Reply {
        if (String(body) == "boom") throw StackOverflowError("/data/user/0/secret-path")
        if (String(body) == "oom") throw OutOfMemoryError("/data/user/0/secret-path")
        if (String(body) == "stream") return Reply(200, "", SlowStream(3_000))
        return Reply(200, "{\"bytes\":${body.size}}")
    }
}
/** Mirrors the real chunk route and its limit; the real file needs the whole gateway, which this harness does not compile. */
object AttachmentRoutes {
    const val CHUNK_BODY_BYTES = 131_072
    const val RAW_CHUNK_BYTES = 1 shl 20
    fun isRawContent(type: String?) = type?.substringBefore(';') == "application/octet-stream"
    private val chunk = Regex("/api/attachments/[0-9a-f-]{36}/content/\\d{1,12}")
    fun isChunk(method: String, path: String) = method == "PUT" && chunk.matches(path)
}
object TokenLimits { const val BODY_BYTES = 1 shl 20; fun isTokenPath(path: String) = false }
/** Mirrors the project file-write route and the record limit of ProjectRoutes and ProjectLimits (ProjectArchive.kt). */
object ProjectRoutes {
    private val fileWrite = Regex("/api/projects/[^/]+/files/write")
    fun isFileWrite(method: String, path: String): Boolean = method == "POST" && fileWrite.matches(path.substringBefore('?'))
}
object ProjectLimits { const val MAX_FILE_RECORD_BYTES = 262_144 * 6 + 4_096 }
object WebAssets {
    val files = mapOf("/index.html" to "index.html")
    val securityHeaders = mapOf("X-Content-Type-Options" to "nosniff")
    fun type(file: String) = "application/octet-stream"
    fun headersFor(path: String) = emptyMap<String, String>()
}

/** Emits one event every 500 ms for [millis], then ends: a streamed reply that outlives any read budget. */
class SlowStream(private val millis: Long) : java.io.InputStream() {
    private val started = System.currentTimeMillis()
    private var pending = ByteArray(0)
    private var finished = false
    override fun read(): Int {
        val single = ByteArray(1)
        return if (read(single, 0, 1) < 0) -1 else single[0].toInt() and 0xff
    }
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (pending.isEmpty()) {
            if (finished) return -1
            val elapsed = System.currentTimeMillis() - started
            if (elapsed >= millis) { pending = "data: end\n\n".toByteArray(); finished = true }
            else { Thread.sleep(minOf(500L, millis - elapsed)); pending = "data: tick\n\n".toByteArray() }
        }
        val count = minOf(length, pending.size)
        pending.copyInto(buffer, offset, 0, count); pending = pending.copyOfRange(count, pending.size)
        return count
    }
}

/** Mirrors the code constant of the real SpeechEngineHolder (SpeechEngineHolder.kt); that file needs the whole speech stack. */
class SpeechEngineHolder {
    companion object { const val CODE_ENGINE_UNAVAILABLE = "ENGINE_UNAVAILABLE" }
}

/** Mirrors the request-language rule and message of the real SpeechLanguage (SpeechLanguage.kt, WhisperLanguages); the real file needs PersonalProfile. */
object SpeechLanguage {
    const val AUTO_REQUEST = "auto"
    private val supported = setOf("it", "en", "fr", "de", "es", "pt")
    val UNSUPPORTED: String get() = "language must be \"$AUTO_REQUEST\" or a language the speech engine supports, such as ${supported.sorted().joinToString(", ")}."
    fun accepts(tag: String?): Boolean {
        val value = tag?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return true
        return value == AUTO_REQUEST || value.substringBefore('-') in supported
    }
}
