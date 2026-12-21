package nodellm.gateway

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import java.util.UUID

/** A quota (file size, file count, project size) was reached. The text is written for the caller, and the model reads it instead of "Tool failed.". */
internal class ProjectLimit(message: String) : RuntimeException(message), ClientSafeFailure {
    override val clientMessage: String get() = message!!
}

/** Owner-private virtual coding projects. User paths never become filesystem paths. */
internal class ProjectCatalog(private val read: (String,String)->JsonObject?, private val write: (String,String,JsonObject)->Unit,
                              private val remove: (String,String)->Unit, private val timestamp: (String)->Long) {
    internal val history = ProjectHistory(read,write,remove,timestamp)
    val files = ProjectFiles(read,write,remove,::get,::save,history)
    val writes = ProjectWrites(files,history,::get,ProjectVersions())
    /** Owner-bound archive and import sessions; one instance per workspace, so sessions outlive single requests. */
    val transfers = ProjectTransfers()
    private fun ids(user: String): List<String> = WorkspaceIndexInvalid.read { read(user,"projects")?.let { WorkspaceRecordInvalid.checked { WorkspaceSummary.projectIndex(it) } } ?: emptyList() }
    fun known(user: String,id: String): Boolean { UUID.fromString(id);return id in ids(user) }
    fun get(user: String,id: String): JsonObject {
        if(!known(user,id))throw NoSuchElementException("Project unavailable")
        return (read(user,"project.$id") ?: throw WorkspaceRecordInvalid("Saved project metadata is unavailable")).also { WorkspaceRecordInvalid.checked { WorkspaceSummary.project(id,it) } }
    }
    private fun save(user: String,data: JsonObject) { data.addProperty("updatedAt",timestamp(user));write(user,"project.${data.get("id").asString}",data) }
    fun list(user: String): List<JsonObject> = listing(user).complete()
    fun listing(user: String) = WorkspaceListing.scan(ids(user)) { get(user,it) }
    fun count(user: String) = ids(user).size
    fun create(user: String,title: String): JsonObject = createFrom(user,title,emptyList())
    /** Creates a project holding [files]; every record is written before the index, and a failure removes them all. */
    fun createFrom(user: String,title: String,files: List<ArchivedFile>): JsonObject {
        title(title);ProjectLimits.validate(files);val ids=ids(user);if(ids.size>=32)throw ProjectLimit("The 32-project limit was reached")
        val id=UUID.randomUUID().toString();val written=mutableListOf<String>();val records=JsonArray();val now=timestamp(user)
        try {
            for(file in files) {
                val record="project.$id.file.${UUID.randomUUID()}"
                write(user,record,JsonObject().apply { addProperty("path",file.path);addProperty("content",file.text) });written+=record
                records.add(JsonObject().apply { addProperty("path",file.path);addProperty("bytes",ProjectLimits.utf8Length(file.text).toLong());addProperty("version",1L)
                    addProperty("record",record);addProperty("createdBy","user");addProperty("updatedBy","user") })
            }
            val project=JsonObject().apply { addProperty("id",id);addProperty("title",title);addProperty("createdAt",now);addProperty("updatedAt",now);add("files",records) }
            write(user,"project.$id",project);written+="project.$id"
            index(user,ids+id)
            return project
        } catch(error: Exception) { written.forEach { runCatching { remove(user,it) } };throw error }
    }
    /** Every file of the project, sorted by path, with its complete text: the input of archives and duplicates. */
    fun exportFiles(user: String,id: String): List<ArchivedFile> = get(user,id).getAsJsonArray("files").map { it.asJsonObject.get("path").asString }.sorted()
        .map { path -> ArchivedFile(path,files.get(user,id,path).get("content").asString) }
    fun rename(user: String,id: String,title: String): JsonObject { title(title);return get(user,id).apply { addProperty("title",title);save(user,this) } }
    fun delete(user: String,id: String) {
        val project=get(user,id);index(user,ids(user)-id)
        project.getAsJsonArray("files").forEach { runCatching { remove(user,it.asJsonObject.get("record").asString) } }
        history.purge(user,id)
        runCatching { remove(user,"project.$id") }
    }
    fun view(project: JsonObject)=project.deepCopy().apply { getAsJsonArray("files").forEach { it.asJsonObject.remove("record") } }
    private fun index(user: String,ids: List<String>)=write(user,"projects",JsonObject().apply { add("ids",JsonArray().apply { ids.forEach(::add) }) })
    internal fun title(value: String) { require(value.isNotBlank()&&value.length<=100&&value.none { it<' ' }) { "Project title must contain 1–100 printable characters" } }
}
