package nodellm.gateway

import nodellm.core.ModelTool

/**
 * Synonyms a small model uses for the single required argument of a tool, per tool. A call that names exactly one unknown key
 * from this table, and does not also name the canonical key, gets that value under the canonical key. Tools with more than one
 * required argument are never healed: which value belongs to which key would be a guess.
 */
internal object ArgumentSynonyms {
    private val table: Map<String, Map<String, Set<String>>> = mapOf(
        "web.search" to mapOf("query" to setOf("q", "search_query", "search", "text", "keyword", "search_term")),
        "web.fetch" to mapOf("url" to setOf("uri", "href", "link", "address")),
        ProjectWriteTool.READ to mapOf("path" to setOf("file", "filename", "file_path", "filepath")),
        ProjectDeleteTool.NAME to mapOf("path" to setOf("file", "filename", "file_path", "filepath")),
        ChatSearchTool.NAME to mapOf("query" to setOf("q", "search_query", "search", "text", "keyword")),
        KnowledgeSearchTool.NAME to mapOf("query" to setOf("q", "search_query", "search", "text", "keyword")),
        DocumentReadTool.NAME to mapOf("id" to setOf("attachment_id", "attachmentId", "document_id", "document")),
    )

    /** The healed arguments, and the unknown key that was renamed to [to]. Field names only leave this object. */
    class Healed(val arguments: Map<String, String>, val from: String, val to: String)

    /** Null when the call needs no healing or cannot be healed without a guess. */
    fun heal(schema: ModelTool, arguments: Map<String, String>): Healed? {
        val required = schema.arguments.map { it.first }.filterNot { it in schema.optional }
        val canonical = required.singleOrNull() ?: return null
        if (canonical in arguments) return null
        val known = schema.arguments.map { it.first }.toSet()
        val alias = (arguments.keys - known).singleOrNull() ?: return null
        if (alias !in table[schema.name]?.get(canonical).orEmpty()) return null
        return Healed(arguments - alias + (canonical to arguments.getValue(alias)), alias, canonical)
    }
}
