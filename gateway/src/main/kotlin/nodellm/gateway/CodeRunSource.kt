package nodellm.gateway

import nodellm.core.Identity

/**
 * Runs a saved Work project file: the server reads its current content under the owner's lock and hands the sandbox
 * plain code and language. The model names only a path; the project is bound by the server, never by the model.
 */
internal object CodeRunSource {
    private const val PROJECT_ONLY = "Project files run only in a Work project conversation. Pass code with language instead."

    /** Admission check for a path run: a bound project, a language the file name selects, and no conflicting language. */
    fun check(arguments: Map<String, String>) { language(arguments) }

    private fun language(arguments: Map<String, String>): SandboxLanguage {
        require("project" in arguments) { PROJECT_ONLY }
        val path = arguments.getValue("path")
        val byName = SandboxLanguages.byFileName(path) ?: throw IllegalArgumentException(
            "No sandbox language runs ${path.take(160)}. Available languages: ${CodeRunTool.listing()}. Rename the file or pass code with language.")
        arguments["language"]?.let { requested ->
            require(SandboxLanguages.find(requested)?.id == byName.id) {
                "language '${requested.take(32)}' does not match ${path.take(160)}, which runs as ${byName.id}. Omit language or pass ${byName.id}." }
        }
        CodeRunTool.available(byName)
        return byName
    }

    /** A run that names a project file and also sends code: when the code is the file's own text (line endings and trailing blanks
     *  aside) the file is the source and the code is dropped. Any other pair is kept, so [CodeRunTool.validate] still refuses it. */
    fun reconciled(tool: String, workspace: UserWorkspace?, identity: Identity, arguments: Map<String, String>): Map<String, String> {
        if (!CodeRunTool.isCodeTool(tool) || "path" !in arguments || "code" !in arguments || "project" !in arguments) return arguments
        val file = runCatching { content(workspace ?: return arguments, identity, arguments) }.getOrNull() ?: return arguments
        return if (normalizeText(file) == normalizeText(arguments.getValue("code"))) arguments - "code" else arguments
    }

    /** The arguments the sandbox receives. A path run of a code tool becomes code and language, read now from the caller's own project. */
    fun inline(tool: String, workspace: UserWorkspace?, identity: Identity, arguments: Map<String, String>): Map<String, String> {
        if (!CodeRunTool.isCodeTool(tool) || "path" !in arguments) return arguments
        require("code" !in arguments) { "${CodeRunTool.NAME} needs exactly one of code or path." }
        val language = language(arguments)
        val store = workspace ?: throw ToolUnavailable("Project files are not available on this node.")
        val path = arguments.getValue("path")
        val code = content(store, identity, arguments)
        val modules = SandboxModules.frame(path, SandboxModules.collect(store, identity.userId, arguments.getValue("project"), language, path))
        return mapOf("code" to code, "language" to language.id, CodeRunTool.MODULES to modules)
    }

    /** Digest (SHA-256 of code, language and modules) of the source a path run executes; null for any other run. Shown on the approval record. */
    fun digest(tool: String, arguments: Map<String, String>, inlined: Map<String, String>): String? =
        if (!CodeRunTool.isCodeTool(tool) || "path" !in arguments) null
        else ProjectBase.sha256(listOf(inlined["code"], inlined["language"], inlined[CodeRunTool.MODULES]).joinToString("\u0000"))

    /** Refuses execution when the source now differs from the source that was approved (the file was rewritten after approval). */
    fun verify(approved: String?, tool: String, arguments: Map<String, String>, inlined: Map<String, String>) {
        if (approved != null && digest(tool, arguments, inlined) != approved) throw ApprovedSourceChanged()
    }

    /** The current text of the project file a path run names, read under the owner's lock. */
    private fun content(store: UserWorkspace, identity: Identity, arguments: Map<String, String>): String {
        val path = arguments.getValue("path")
        return try {
            store.ownedProjects(identity.userId) { it.read(identity.userId, arguments.getValue("project"), path) }.get("content").asString
        } catch (error: RuntimeException) {
            if (error !is IllegalArgumentException && error !is NoSuchElementException) throw error
            throw IllegalArgumentException("No project file '${path.take(160)}'. Use a path exactly as listed in the project files.")
        }
    }

    private fun normalizeText(text: String): String = text.replace("\r\n", "\n").trimEnd()
}

/** The project file changed between approval and execution; the run is refused and the owner asks again. */
internal class ApprovedSourceChanged : RuntimeException("The file changed after approval; ask again to run it."), ClientSafeFailure {
    override val clientMessage: String get() = message!!
}
