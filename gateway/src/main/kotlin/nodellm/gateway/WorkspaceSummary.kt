package nodellm.gateway

import com.google.gson.JsonObject
import java.util.UUID

/** Validate persisted summaries before listing, sorting or handing them to another workspace consumer. */
internal object WorkspaceSummary {
    private fun number(data: JsonObject, key: String, max: Long = Long.MAX_VALUE, min: Long = 1) =
        HistoryFormat.number(data, key, min, max)
    private fun optional(data: JsonObject, key: String, validate: () -> Unit) { if (data.has(key)) validate() }
    fun projectIndex(data: JsonObject): List<String> {
        HistoryFormat.keys(data, setOf("ids"))
        val ids = data.get("ids")
        require(ids.isJsonArray && ids.asJsonArray.size() <= 32)
        val values = ids.asJsonArray.map {
            require(it.isJsonPrimitive && it.asJsonPrimitive.isString)
            it.asString.also { id -> require(UUID.fromString(id).toString() == id) }
        }
        require(values.distinct().size == values.size)
        return values
    }
    fun manifest(id: String, data: JsonObject) {
        require(HistoryFormat.uuid(data, "id") == id)
        number(data, "version")
        val refs = data.get("refs"); val sizes = data.get("sizes")
        require(refs != null && refs.isJsonArray && sizes != null && sizes.isJsonArray)
        require(refs.asJsonArray.size() == sizes.asJsonArray.size() && refs.asJsonArray.size() <= 2048)
        refs.asJsonArray.forEach {
            require(it.isJsonPrimitive && it.asJsonPrimitive.isString)
            val prefix = "$id.record."; val key = it.asString
            require(key.startsWith(prefix) && UUID.fromString(key.removePrefix(prefix)).toString() == key.removePrefix(prefix))
        }
        require(sizes.asJsonArray.sumOf {
            require(it.isJsonPrimitive && it.asJsonPrimitive.isNumber)
            it.asBigDecimal.longValueExact().also { size -> require(size in 1..524288) }
        } <= 5L shl 20)
    }
    fun chat(id: String, data: JsonObject) {
        require(HistoryFormat.uuid(data, "id") == id)
        require(HistoryFormat.text(data, "title", 120).isNotEmpty()) // Preserve legacy automatic multiline titles.
        number(data, "updatedAt", 253402300799999L)
        HistoryFormat.flag(data, "archived")
        for (key in listOf("familyId", "parentId", "projectId")) optional(data, key) { HistoryFormat.uuid(data, key) }
        optional(data, "branchCreatedAt") { number(data, "branchCreatedAt", 253402300799999L) }
        optional(data, "forkIndex") { number(data, "forkIndex", 2047, 0) }
        optional(data, "branchMode") { require(HistoryFormat.text(data, "branchMode", 16) in setOf("edit", "regenerate")) }
        optional(data, "contextEdited") { HistoryFormat.flag(data, "contextEdited") }
        optional(data, "titleVersion") { number(data, "titleVersion") }
        val paged = data.has("paged") && HistoryFormat.flag(data, "paged")
        if (paged) {
            number(data, "version")
            number(data, "totalMessages", 2048, 0)
        } else HistoryFormat.rows(data, "messages", 128).forEach(WorkspaceMessage::validate)
    }
    fun project(id: String, data: JsonObject) {
        require(HistoryFormat.uuid(data, "id") == id)
        val title = HistoryFormat.text(data, "title", 100)
        require(title.isNotBlank() && title.none { it < ' ' })
        number(data, "createdAt", 253402300799999L)
        number(data, "updatedAt", 253402300799999L)
        val files = HistoryFormat.rows(data, "files", ProjectLimits.MAX_FILES)
        val paths = files.map { HistoryFormat.text(it, "path", 160) }
        require(paths.distinct().size == paths.size)
        var bytes = 0L
        files.forEach { file ->
            val path = HistoryFormat.text(file, "path", 160)
            require(path.isNotEmpty() && path.split('/').all { it.isNotEmpty() && it !in setOf(".", "..") })
            require(path.none { it < ' ' || it == '\\' || it == ':' })
            require(paths.none { it != path && (it.startsWith("$path/") || path.startsWith("$it/")) })
            bytes += number(file, "bytes", ProjectLimits.MAX_FILE_BYTES.toLong(), 0)
            number(file, "version")
            val record = HistoryFormat.text(file, "record", 128)
            val prefix = "project.$id.file."
            require(record.startsWith(prefix) && UUID.fromString(record.removePrefix(prefix)).toString() == record.removePrefix(prefix))
            for (key in listOf("createdBy", "updatedBy")) optional(file, key) {
                require(HistoryFormat.text(file, key, 16) in setOf("user", "model"))
            }
        }
        require(bytes <= ProjectLimits.MAX_PROJECT_BYTES)
    }
}
