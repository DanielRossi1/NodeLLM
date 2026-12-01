package nodellm.gateway

/**
 * Read-only list of the languages this node runs now, for any signed-in user (Work's Run button, API clients).
 * It shows only identity, label, runtime and file extensions; the master's enable switches stay in SandboxAdminRoutes.
 */
internal object SandboxRoutes {
    const val PATH = "/api/sandbox/languages"

    fun reply(method: String): Reply =
        if (method == "GET") Reply.json(200, mapOf("languages" to SandboxLanguages.available().map(::publicView)))
        else Reply.error(405, "METHOD_NOT_ALLOWED", "Method not supported.")

    fun publicView(language: SandboxLanguage): Map<String, Any> = mapOf("id" to language.id, "label" to language.label,
        "runtime" to language.runtime, "extensions" to language.extensions.sorted())
}
