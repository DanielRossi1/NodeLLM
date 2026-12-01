package nodellm.gateway

/** A conversation whose Work project no longer exists (deleted, or not owned) runs as a plain chat: project tools are
 *  removed from the request and nothing is refused. Only a live, owned project binds project files and project tools. */
internal object ProjectDetachment {
    /** The requested project with its entries when it is still owned and present; null means a plain chat. */
    fun <T> resolve(requested: String?, owned: (String) -> Boolean, load: (String) -> T): Pair<String, T>? {
        if (requested == null) return null
        return try { if (owned(requested)) requested to load(requested) else null } catch (_: NoSuchElementException) { null }
    }

    /** Without a live project, tools that need one are dropped from the request; the rest are kept as asked. */
    fun tools(requested: List<String>, project: String?, needsProject: (String) -> Boolean): List<String> =
        if (project != null) requested else requested.filterNot(needsProject)
}
