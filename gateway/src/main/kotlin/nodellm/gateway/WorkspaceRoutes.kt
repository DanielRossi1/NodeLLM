package nodellm.gateway

import com.google.gson.JsonObject
import nodellm.core.Identity
import nodellm.core.Role

class WorkspaceRoutes(private val storage: UserWorkspace, private val skills: (Identity, Set<String>?) -> String = { _, _ -> "" },
                      private val defaults: () -> nodellm.core.SamplingSettings? = { null },
                      private val runs: RunOwnerCleanup = RunOwnerCleanup.NONE,
                      private val tokenLimit: (Identity) -> Int = { 2048 }) {
    fun handle(identity: Identity, method: String, path: String, type: String?, body: ByteArray): Reply? {
        if (!path.startsWith("/api/history/") && path != "/api/projects" && !path.startsWith("/api/projects/") && path != "/api/profile" && path != "/api/chats" && !path.startsWith("/api/chats/")) return null
        if (identity.role == Role.USER && "inference:submit" !in identity.scopes) return Reply.error(403, "SCOPE_REQUIRED", "The key cannot use workspace data.")
        return try {
            val limit = RequestBodyLimits.maximumBytes(method, path, type)
            if (body.size > limit) return if (ProjectRoutes.isFileWrite(method, path)) RequestBodyLimits.tooLarge(limit)
                else Reply.error(413, "BODY_TOO_LARGE", "The conversation exceeds ${limit / 1024} KiB: create a new chat.")
            if (method in setOf("PATCH", "POST", "PUT") && type?.substringBefore(';') != "application/json")
                return Reply.error(415, "JSON_REQUIRED", "JSON is required.")
            val user = identity.userId
            if(path.startsWith("/api/history/"))return storage.historyRoute(user,method,path,body,identity.role==nodellm.core.Role.MASTER)
            // Deleting a project purges its runs first (same rules as a chat); the storage route alone would leave them on disk.
            if (method == "DELETE" && PROJECT_ROOT.matches(path)) {
                val id = path.removePrefix("/api/projects/")
                if (!storage.ownsProject(user, id)) return Reply.error(404, "NOT_FOUND", "Project unavailable")
                check(runs.removeProject(storage, user, id)); return Reply.json(200, mapOf("deleted" to true, "chatsPreserved" to true))
            }
            // Bulk deletes stay separate: chats never delete projects, projects never delete chats.
            if (method == "DELETE" && path == "/api/projects") {
                val ids = storage.projectIds(user); ids.forEach { check(runs.removeProject(storage, user, it)) }
                return Reply.json(200, mapOf("deleted" to true, "count" to ids.size, "chatsPreserved" to true))
            }
            storage.projectRoute(user,method,path,body)?.let { return it }
            ChatSearchRoutes(storage).handle(user,method,path,body)?.let { return it }
            ChatBranchRoutes(storage, runs).handle(user,method,path,body)?.let { return it }
            PagedChatRoutes(storage).handle(user,method,path,body)?.let { return it }
            when {
                path == "/api/profile" && method == "GET" -> Reply.json(200, storage.profile(user))
                path == "/api/profile" && method == "PATCH" -> Reply.json(200, storage.updateProfile(user, JsonInput.objectFrom(body)))
                path == "/api/chats" && method == "DELETE" -> {
                    val ids = storage.list(user).map { it.get("id").asString }; ids.forEach { check(runs.removeChat(storage, user, it)) }
                    Reply.json(200, mapOf("deleted" to true, "count" to ids.size, "projectsPreserved" to true))
                }
                path == "/api/chats" && method == "GET" -> Reply.json(200, storage.listing(user).let { mapOf("chats" to it.readable,"unreadable" to it.unreadable) })
                path == "/api/chats" && method == "POST" -> Reply.json(201, storage.saveChat(user, null, JsonInput.objectFrom(body)))
                path.startsWith("/api/chats/") -> {
                    val id = path.removePrefix("/api/chats/")
                    // Removal does not read the header first: a damaged chat must stay deletable (see ChatDeletion).
                    if (method == "DELETE") {
                        if (!storage.stored(user, id)) return Reply.error(404, "NOT_FOUND", "Chat unavailable.")
                        check(runs.removeChat(storage, user, id)); return Reply.json(200, mapOf("deleted" to true))
                    }
                    val chat = storage.chat(user, id) ?: return Reply.error(404, "NOT_FOUND", "Chat unavailable.")
                    when (method) {
                        "GET" -> Reply.json(200, chat)
                        "PUT" -> Reply.json(200, storage.saveChat(user, id, JsonInput.objectFrom(body)))
                        "PATCH" -> {
                            val data = JsonInput.objectFrom(body)
                            require(data.keySet().let { it == setOf("archived") || it == setOf("archived", "expectedVersion") } &&
                                data.get("archived").isJsonPrimitive && data.get("archived").asJsonPrimitive.isBoolean)
                            val expected = if (data.has("expectedVersion")) WholeNumber.long(data.get("expectedVersion"), "expectedVersion") else null
                            Reply.json(200, storage.archive(user, id, data.get("archived").asBoolean, expected))
                        }
                        else -> Reply.error(405, "METHOD_NOT_ALLOWED", "Method not supported.")
                    }
                }
                else -> Reply.error(405, "METHOD_NOT_ALLOWED", "Method not supported.")
            }
        } catch (error: WorkspaceIndexInvalid) { Reply.error(503,"WORKSPACE_DAMAGED",error.message!!) }
        catch (error: WorkspaceRecordInvalid) { Reply.error(503,"WORKSPACE_DAMAGED",error.message!!) }
        catch (error: WorkspaceUnreadable) { Reply.error(503,"WORKSPACE_DAMAGED",error.message!!) }
        catch (_: NoSuchElementException) { Reply.error(404,"NOT_FOUND","Project or file unavailable") }
        catch (error: ChatRunsActive) { Reply.error(409,"CHAT_RUN_ACTIVE",error.message!!) }
        catch (error: HistoryLimit) { Reply.error(413,"HISTORY_LIMIT",error.message!!) }
        catch (error: HistoryDisabled) { Reply.error(409,"HISTORY_DISABLED",error.message!!) }
        catch (error: HistoryBusy) { Reply.error(409,"HISTORY_BUSY",error.message!!) }
        catch (error: HistoryOffset) { Reply.error(409,"HISTORY_OFFSET",error.message!!) }
        catch (error: ProjectLimit) { Reply.error(413,"PROJECT_LIMIT",error.message!!) }
        catch (error: ProjectChanged) { Reply.error(409,"FILE_CHANGED",error.message!!) }
        catch (error: ChatVersionConflict) { Reply.error(409,"CHAT_CHANGED",error.message!!) }
        catch (error: WorkspaceFieldInvalid) { Reply.error(400, "INVALID_WORKSPACE", error.message!!) }
        catch (error: InvalidField) { Reply.error(400, "INVALID_WORKSPACE", error.message!!) }
        catch (_: IllegalArgumentException) { Reply.error(400, "INVALID_WORKSPACE", if(path.startsWith("/api/history/")) "Invalid history backup or transfer. Use a NodeLLM version 1 JSON backup with valid records and checksum." else "Invalid personal data or conversation.") }
        catch (_: Exception) { Reply.error(503, "WORKSPACE_UNAVAILABLE", if(path.startsWith("/api/projects")) "Could not access project storage. Check free space." else "Could not save. Check free storage.") }
    }
    fun historyEnabled(identity: Identity) = storage.profile(identity.userId).get("historyEnabled").asBoolean
    fun ownsProject(identity: Identity, id: String) = storage.ownsProject(identity.userId, id)
    fun projectEntries(identity: Identity, id: String): List<ProjectFileEntry> = storage.projectFiles(identity.userId, id)
    fun projectText(identity: Identity, id: String, path: String): String? = runCatching { storage.readForModel(identity.userId, id, path)["content"].asString }.getOrNull()
    fun ownsChat(identity: Identity, id: String) = runCatching { storage.chat(identity.userId, id) != null }.getOrDefault(false)
    /** Messages stored for the chat (paged or legacy), 0 when unavailable. */
    fun chatMessageCount(identity: Identity, id: String): Int = runCatching { storage.chat(identity.userId, id)?.let { header ->
        if (header.has("totalMessages")) header.get("totalMessages").asInt else header.getAsJsonArray("messages")?.size() ?: 0 } ?: 0 }.getOrDefault(0)
    /** Every stored message of an owned chat, or null when it is missing, too large or unreadable. */
    fun chatMessages(identity: Identity, id: String): List<JsonObject>? = runCatching { ChatArchiveMessages.read(storage, identity.userId, id) }.getOrNull()
    /** [selected] are the skills this turn may index (null: every skill the node allows). */
    fun personalize(identity: Identity, request: GenerationRequest, selected: Set<String>? = null): GenerationRequest {
        val profile = storage.profile(identity.userId)
        val parameters = defaults()?.defaultsFor(request.parameters,request.suppliedParameters,tokenLimit(identity)) ?: request.parameters
        return request.copy(parameters = PersonalTurn.apply(profile, parameters.copy(thinkingEffort = request.parameters.thinkingEffort),
            skills(identity, selected)))
    }
    private companion object { val PROJECT_ROOT = Regex("/api/projects/[^/?]+") }
}
