package nodellm.gateway

import com.google.gson.JsonObject
import java.io.File
import java.util.UUID

/** Platform-private, per-user storage; no caller-supplied filesystem names. */
class UserWorkspace(private val root: File? = null,attachments: AttachmentStore? = null,internal val limits: HistoryLimits = HistoryLimits()) {
    private val memory = java.util.concurrent.ConcurrentHashMap<Pair<String,String>,JsonObject>()
    private val records = WorkspaceRecordStore(root, memory)
    private val lastTimestamps = java.util.concurrent.ConcurrentHashMap<String,Long>()
    private val owners = OwnerWorkspaceLocks()
    private fun <T> owned(user: String,body: ()->T): T = owners.withOwner(user,body)
    private val journal = HistoryJournal(::rawNames,::readRaw,::write,::removeFile)
    private val links=WorkspaceAttachmentLinks(this,attachments)
    private val paged = PagedChatArchive(::read,::write,::removeFile,::timestamp,links::validate)
    internal val projects = ProjectCatalog(::read,::write,::removeFile,::timestamp)
    internal fun projectRoute(user: String,method: String,path: String,body: ByteArray) = owned(user) { ProjectRoutes(projects).handle(user,method,path,body) }
    internal fun ownsProject(user: String,id: String) = owned(user) { runCatching { projects.known(user,id) }.getOrDefault(false) }
    fun projectIds(user: String): List<String> = owned(user) { projects.list(user).map { it.get("id").asString } }
    internal fun readForModel(user: String,id: String,path: String): JsonObject = owned(user) { projects.files.get(user,id,path) }
    /** One owner-locked section for read-modify-write by model tools (the lock is re-entrant). */
    internal fun <T> withOwnerLock(user: String,body: ()->T): T = owned(user,body)
    internal fun projectFiles(user: String,id: String): List<ProjectFileEntry> = owned(user) { projects.get(user,id).getAsJsonArray("files").map { it.asJsonObject.let { file -> ProjectFileEntry(file.get("path").asString, file.get("bytes").asLong) } } }
    /** Model writes, edits, deletes, reads and restores run under the owner lock inside [ProjectWrites] (re-entrant). */
    internal fun <T> ownedProjects(user: String,body: (ProjectWrites)->T): T = owned(user) { body(projects.writes) }
    private val titles = ChatTitles(::read,::write,::removeFile)
    private val deletion = ChatDeletion(::chat,::listing,::rawNames,::removeFile,paged,links,titles)
    private val branches = ChatBranches(this,paged)
    private val transfers = HistoryTransfers(HistoryExport(this,projects)::snapshot,HistoryImport(this,paged,projects,journal,::read,::write)::restore)
    internal fun historyRoute(user: String,method: String,path: String,body: ByteArray,master: Boolean=false): Reply? = owned(user) { journal.prepare(user);return@owned HistoryRoutes(transfers,this).handle(user,method,path,body,master) }
    fun historyBackup(user: String,id: String): String = owned(user) { journal.prepare(user);return@owned transfers.text(user,id) }
    private fun names(user: String): List<String> { journal.prepare(user);return rawNames(user) }
    private fun rawNames(user: String): List<String> {
        val dir=directory(user) ?: return memory.keys.filter { it.first==user }.map { it.second }
        if(!dir.exists())return emptyList()
        return (dir.listFiles() ?: throw java.io.IOException("Cannot list workspace storage")).filter { it.extension in setOf("json","partial") }.map { it.nameWithoutExtension }.distinct()
    }
    private fun removeFile(user: String,name: String) {
        val file = directory(user)?.resolve("$name.json")
        if (file == null) memory.remove(user to name) else {
            for (suffix in listOf("json","partial")) directory(user)!!.resolve("$name.$suffix").let { check(!it.exists() || it.delete()) }
        }
    }
    private fun timestamp(user: String): Long {
        val previous = lastTimestamps.getOrPut(user) { listing(user).readable.firstOrNull()?.get("updatedAt")?.asLong ?: 0L }
        return maxOf(System.currentTimeMillis(),previous+1).also { lastTimestamps[user] = it }
    }
    private fun directory(user: String): File? = records.directory(user)
    private fun read(user: String,name: String): JsonObject? { journal.prepare(user);return readRaw(user,name) }
    private fun readRaw(user: String, name: String): JsonObject? = records.readRaw(user,name)
    private fun write(user: String, name: String, value: JsonObject) = records.write(user,name,value)
    fun profile(user: String): JsonObject = owned(user) { PersonalProfile.defaults(read(user, "profile") ?: JsonObject().apply {
        addProperty("displayName", user); addProperty("instructions", "")
        addProperty("thinkingEffort", PersonalProfile.DEFAULT_THINKING_EFFORT); addProperty("historyEnabled", true)
        addProperty("approvalMode", "ask")
    }) }
    fun updateProfile(user: String, data: JsonObject): JsonObject = owned(user) {
        val result = PersonalProfile.update(profile(user),data)
        write(user, "profile", result)
        return@owned result
    }
    private fun storedIds(user: String) = names(user).map { it.removeSuffix(".meta") }.filter { runCatching { UUID.fromString(it) }.isSuccess }.distinct()
    fun list(user: String): List<JsonObject> = listing(user).complete()
    internal fun listing(user: String): WorkspaceListing = WorkspaceListing.scan(owned(user) { storedIds(user) }) { id -> chat(user,id)?.apply { remove("messages") } }
    /** Stored records, versions included; see [chatCount] for the figure the chat limit applies to. */
    fun count(user: String): Int = owned(user) { storedIds(user).size }
    fun chatCount(user: String): Int = owned(user) { limits.chats(listing(user)) }
    internal fun requireRoomForChat(user: String) = owned(user) { limits.requireNewChat(count(user)) { listing(user) } }
    /** A new version only checks the hard record bound; it never deletes anything and has no per-chat cap. */
    internal fun requireRoomForVersion(user: String) = owned(user) { limits.requireNewVersion(count(user)) }
    internal fun requireRoomForImport(user: String,incoming: Int) = owned(user) { limits.requireImport(count(user),incoming) { listing(user) } }
    /** Deletes the whole storage folder and in-memory records of one user; an unknown user is a no-op. */
    fun purge(user: String) = owned(user) { directory(user)?.takeIf { it.exists() }?.let { check(it.deleteRecursively()) }; memory.keys.removeAll { it.first == user }; lastTimestamps.remove(user) }
    fun chat(user: String,id: String): JsonObject? = owned(user) {
        UUID.fromString(id); return@owned (paged.header(user,id)?.let { paged.view(it) } ?: read(user,id)?.let { ChatKind.ensureLegacy(it) { value -> write(user,id,value) } })?.also { WorkspaceRecordInvalid.checked { WorkspaceSummary.chat(id,it) } }?.let { titles.decorate(user,it) }?.apply { if(has("projectId")&&!projects.known(user,get("projectId").asString))remove("projectId") }
    }
    fun saveChat(user: String, id: String?, data: JsonObject): JsonObject = owned(user) {
        require(profile(user).get("historyEnabled").asBoolean) { "Chat history is disabled" }
        require(data.keySet().containsAll(setOf("title", "messages")) && data.keySet().all { it in setOf("title","messages","projectId","kind") }); ChatKind.requestedFrom(data)
        val projectId=data.get("projectId")?.also { require(it.isJsonPrimitive&&it.asJsonPrimitive.isString&&projects.known(user,it.asString)) }?.asString
        val title = data.get("title")
        require(title.isJsonPrimitive && title.asJsonPrimitive.isString && title.asString.length in 1..120)
        val messages = data.getAsJsonArray("messages")
        require(messages.size() <= 128)
        messages.forEachIndexed { index, it -> FieldRules.within("messages[$index]") { WorkspaceMessage.validate(it.asJsonObject) };links.validate(user,it.asJsonObject) }
        val key = id ?: UUID.randomUUID().toString()
        if (id != null) { require(chat(user,id) != null) { "Chat unavailable" }; require(paged.header(user,id) == null) { "Use the incremental protocol for this chat" } }
        else requireRoomForChat(user)
        val result = data.deepCopy().apply { addProperty("title", ChatTitles.sanitize(title.asString)); addProperty("id", key); addProperty("updatedAt",timestamp(user)); addProperty("archived", false) }.also { ChatKind.stampSaved(it, id?.let { old -> read(user,old) }, ChatKind.requestedFrom(data), messages.asSequence().map { row -> row.asJsonObject }) }
        val previous=id?.let { chat(user,it)?.get("projectId")?.asString };if(id!=null&&projectId!=null)require(projectId==previous)
        (previous?:projectId)?.let { result.addProperty("projectId",it) };write(user, key, result)
        return@owned ChatKind.withoutMarkers(result)
    }
    fun archive(user: String, id: String, archived: Boolean, expected: Long? = null): JsonObject = owned(user) {
        if (paged.header(user,id) != null) return@owned paged.archive(user,id,archived,expected)
        val raw = read(user, id) ?: throw IllegalArgumentException("Chat unavailable")
        if (expected != null) {
            val version = raw.get("version")?.let { WholeNumber.long(it, "version") } ?: 0L
            if (version != expected) throw ChatVersionConflict()
        }
        write(user, id, raw.apply { addProperty("archived", archived) }); return@owned chat(user, id) ?: throw IllegalArgumentException("Chat unavailable")
    }
    fun delete(user: String, id: String): Boolean = owned(user) { deletion.delete(user, id) }
    /** Whether any record of [id] is stored, readable or damaged: removal must find a damaged chat without reading it. */
    internal fun stored(user: String, id: String): Boolean = owned(user) { UUID.fromString(id); id in storedIds(user) }
    internal fun requireDeletable(user: String, id: String) = owned(user) { deletion.requireDeletable(user, id) }
    /** The chat when it reads cleanly, otherwise null; a damaged header is not an error for callers that only need its references. */
    internal fun readableChat(user: String,id: String): JsonObject? = owned(user) { ChatDeletion.readable { chat(user,id) } }
    fun createPaged(user: String,title: String,contextEdited: Boolean=false,projectId: String?=null,kind: String?=null): JsonObject = owned(user) {
        if(projectId!=null)require(projects.known(user,projectId))
        require(profile(user).get("historyEnabled").asBoolean); requireRoomForChat(user); return@owned paged.create(user,ChatTitles.sanitize(title),branch=JsonObject().apply { if(contextEdited)addProperty("contextEdited",true);if(projectId!=null)addProperty("projectId",projectId);if(kind!=null){ChatKind.stamp(this,ChatKind.requested(kind),explicit=true)} })
    }
    fun kindChosen(user: String,id: String): Boolean = owned(user) { (paged.header(user,id) ?: read(user,id))?.let(ChatKind::explicit) == true }
    fun migrate(user: String,id: String): JsonObject = owned(user) {
        paged.header(user,id)?.let { return@owned paged.view(it) }
        val old = read(user,id) ?: throw IllegalArgumentException("Chat unavailable")
        val rows = old.getAsJsonArray("messages").map { it.asJsonObject }
        val result = paged.create(user,old.get("title").asString,id,rows,JsonObject().apply { old.get("projectId")?.let { add("projectId",it) } }.also { ChatKind.stampSaved(it,old,null,rows.asSequence()) })
        removeFile(user,id); return@owned result
    }
    fun removeExchange(user: String,id: String,expected: Long,index: Int): JsonObject = owned(user) {
        val listing = listing(user).complete()
        val expired = links.pendingDeletion(user,id,listing.filter { it.get("id").asString != id })
        val result = paged.removeExchange(user,id,expected,index)
        // The archive is already committed. A failed attachment cleanup must not report a failed deletion.
        if (runCatching { links.delete(user,expired-links.inChat(user,id)) }.isFailure) result.addProperty("attachmentCleanupPending",true)
        return@owned result
    }
    fun detachContext(user: String,id: String,expected: Long) = owned(user) { paged.detach(user,id,expected) }
    fun rows(user: String,id: String,start: Int) = owned(user) { paged.rows(user,id,start) }; internal fun archivedRows(user: String,id: String): List<JsonObject?> = owned(user) { paged.allRows(user,id) }
    fun fork(user: String,id: String,expected: Long,index: Int,mode: String,text: String?) = owned(user) { branches.fork(user,id,expected,index,mode,text) }
    fun renameFamily(user: String,id: String,expected: Long,title: String) = owned(user) { titles.rename(user,chat(user,id) ?: throw IllegalArgumentException("Chat unavailable"),expected,title) }
    fun family(user: String,id: String) = owned(user) { branches.family(user,id) }
    fun archiveFamily(user: String,id: String,archived: Boolean) = owned(user) { branches.family(user,id).map { archive(user,it.get("id").asString,archived) } }
    fun deleteFamily(user: String,id: String) = owned(user) { branches.family(user,id).forEach { delete(user,it.get("id").asString) } }
    fun appendRows(user: String,id: String,expected: Long,messages: List<JsonObject>): JsonObject = owned(user) {
        require(profile(user).get("historyEnabled").asBoolean); return@owned paged.append(user,id,expected,messages)
    }
    fun patchRow(user: String,id: String,expected: Long,index: Int,offset: Int,text: String,changes: JsonObject): JsonObject = owned(user) {
        require(profile(user).get("historyEnabled").asBoolean); return@owned paged.patch(user,id,expected,index,offset,text,changes)
    }
}
