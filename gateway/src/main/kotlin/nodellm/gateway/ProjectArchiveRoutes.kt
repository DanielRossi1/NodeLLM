package nodellm.gateway

/** Project export, import and duplication. Every route runs under the owner's lock and returns null for other paths. */
internal class ProjectArchiveRoutes(private val catalog: ProjectCatalog) {
    private val transfers = catalog.transfers
    private val id = "([0-9a-f-]{36})"
    private val exportArchive = Regex("/api/projects/$id/archive")
    private val duplicate = Regex("/api/projects/$id/duplicate")
    private val importSession = Regex("/api/projects/imports/$id(/chunks|/commit)?")
    private val exportSession = Regex("/api/projects/archives/$id(/chunks/\\d{1,12})?")

    fun handle(user: String, method: String, path: String, body: ByteArray): Reply? {
        val matched = when {
            exportArchive.matches(path) || duplicate.matches(path) || path == "/api/projects/imports" -> true
            else -> importSession.matches(path) || exportSession.matches(path)
        }
        if (!matched) return null
        return try {
            route(user, method, path, body)
        } catch (error: ProjectTransferBusy) {
            Reply.error(409, "PROJECT_TRANSFER_BUSY", error.message!!)
        } catch (error: ProjectOffset) {
            Reply.error(409, "PROJECT_OFFSET", error.message!!)
        } catch (error: IllegalArgumentException) {
            Reply.error(400, "INVALID_PROJECT", error.message ?: "Invalid project archive.")
        }
    }

    private fun route(user: String, method: String, path: String, body: ByteArray): Reply {
        exportArchive.matchEntire(path)?.let { match ->
            if (method != "GET") return unsupported()
            val project = catalog.get(user, match.groupValues[1])
            val content = ProjectArchive.write(catalog.exportFiles(user, project.get("id").asString))
            return Reply.json(200, transfers.openExport(user, archiveName(project.get("title").asString), content))
        }
        duplicate.matchEntire(path)?.let { match ->
            if (method != "POST") return unsupported()
            val source = catalog.get(user, match.groupValues[1])
            val fields = JsonFields(body, emptySet(), setOf("title"))
            val title = if (fields.has("title")) fields.string("title", 100) else copyTitle(source.get("title").asString)
            return Reply.json(201, catalog.view(catalog.createFrom(user, title, catalog.exportFiles(user, source.get("id").asString))))
        }
        if (path == "/api/projects/imports") {
            if (method != "POST") return unsupported()
            val fields = JsonFields(body, setOf("title", "bytes", "sha256"))
            val title = fields.string("title", 100).also { catalog.title(it) }
            return Reply.json(201, transfers.openImport(user, title, fields.int("bytes"), fields.string("sha256", 64)))
        }
        importSession.matchEntire(path)?.let { match ->
            val session = match.groupValues[1]
            return when {
                match.groupValues[2] == "/chunks" && method == "POST" -> {
                    val fields = JsonFields(body, setOf("offset", "base64"))
                    Reply.json(200, transfers.appendImport(user, session, fields.int("offset"), fields.string("base64", ProjectTransfers.CHUNK_CHARACTERS)))
                }
                match.groupValues[2] == "/commit" && method == "POST" -> {
                    JsonFields(body, emptySet())
                    val (title, bytes) = transfers.completedImport(user, session)
                    val project = catalog.createFrom(user, title, ProjectArchive.read(bytes))
                    transfers.close(user, session)
                    Reply.json(201, catalog.view(project))
                }
                match.groupValues[2].isEmpty() && method == "DELETE" -> { transfers.close(user, session); Reply.json(200, mapOf("deleted" to true)) }
                else -> unsupported()
            }
        }
        exportSession.matchEntire(path)?.let { match ->
            val session = match.groupValues[1]
            val chunk = match.groupValues[2]
            return when {
                chunk.startsWith("/chunks/") && method == "GET" -> Reply.json(200, transfers.exportChunk(user, session, chunk.removePrefix("/chunks/").toInt()))
                chunk.isEmpty() && method == "DELETE" -> { transfers.close(user, session); Reply.json(200, mapOf("deleted" to true)) }
                else -> unsupported()
            }
        }
        return unsupported()
    }

    private fun unsupported() = Reply.error(405, "METHOD_NOT_ALLOWED", "Method not supported")
    /** File-name-safe ASCII name for the saved archive; the project title itself stays unchanged. */
    private fun archiveName(title: String): String =
        title.map { if (it.code < 128 && (it.isLetterOrDigit() || it == ' ' || it == '-' || it == '_')) it else '_' }.joinToString("").trim().take(60).ifBlank { "project" } + ".zip"
    /** " (copy)" is seven characters; the base title is cut without splitting a surrogate pair. */
    private fun copyTitle(title: String): String {
        val base = title.take(92).let { if (it.isNotEmpty() && it.last().isHighSurrogate()) it.dropLast(1) else it }
        return "$base (copy)"
    }
}
