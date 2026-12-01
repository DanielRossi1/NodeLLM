package nodellm.gateway

/** Invoked under the workspace monitor after normal caller authentication. */
internal class ProjectRoutes(private val catalog: ProjectCatalog) {
    companion object {
        private val fileWrite = Regex("/api/projects/[^/]+/files/write")
        /** A file save is the one project request that carries a whole file; its body limit follows the stored record size. */
        fun isFileWrite(method: String, path: String): Boolean = method == "POST" && fileWrite.matches(path.substringBefore('?'))
    }
    fun handle(user: String,method: String,target: String,body: ByteArray): Reply? {
        if(target!="/api/projects"&&!target.startsWith("/api/projects/"))return null
        // Query parameters (history paths and versions) follow '?'; they never take part in the route segments.
        val path=target.substringBefore('?');val query=ProjectHistoryRoutes.query(target.substringAfter('?',""))
        if(path=="/api/projects")return when(method) {
            "GET"->Reply.json(200,catalog.listing(user).let { mapOf("projects" to it.readable.map(catalog::view),"unreadable" to it.unreadable) })
            "POST"->Reply.json(201,catalog.view(catalog.create(user,JsonFields(body,setOf("title")).string("title",100))))
            else->Reply.error(405,"METHOD_NOT_ALLOWED","Method not supported")
        }
        ProjectArchiveRoutes(catalog).handle(user,method,path,body)?.let { return it }
        val parts=path.removePrefix("/api/projects/").split('/');val id=parts[0]
        catalog.get(user,id)
        if(parts.size==1)return when(method) {
            "GET"->Reply.json(200,catalog.view(catalog.get(user,id)))
            "PATCH"->Reply.json(200,catalog.view(catalog.rename(user,id,JsonFields(body,setOf("title")).string("title",100))))
            "DELETE"->{catalog.delete(user,id);Reply.json(200,mapOf("deleted" to true,"chatsPreserved" to true))}
            else->Reply.error(405,"METHOD_NOT_ALLOWED","Method not supported")
        }
        if(parts.size!=3||parts[1]!="files")return Reply.error(404,"NOT_FOUND","Project operation unavailable")
        ProjectDeletedRoutes(catalog).handle(user,id,method,parts[2])?.let { return it }
        ProjectHistoryRoutes(catalog).handle(user,id,method,parts[2],query,body)?.let { return it }
        if(method!="POST")return Reply.error(404,"NOT_FOUND","Project operation unavailable")
        return when(parts[2]) {
            "read"->{val fields=JsonFields(body,setOf("path"));Reply.json(200,catalog.files.get(user,id,fields.string("path",160)))}
            "write"->{val fields=JsonFields(body,setOf("path","content","expectedVersion"),optional=setOf("expectedSha256"),maximumBytes=ProjectLimits.MAX_FILE_RECORD_BYTES);Reply.json(200,catalog.files.put(user,id,fields.string("path",160),fields.string("content",ProjectLimits.MAX_FILE_RECORD_BYTES),fields.long("expectedVersion"),"user",
                if(fields.has("expectedSha256"))fields.string("expectedSha256",64) else null))}
            "delete"->{val fields=JsonFields(body,setOf("path","expectedVersion"));catalog.files.delete(user,id,fields.string("path",160),fields.long("expectedVersion"));Reply.json(200,mapOf("deleted" to true))}
            else->Reply.error(404,"NOT_FOUND","Project operation unavailable")
        }
    }
}
