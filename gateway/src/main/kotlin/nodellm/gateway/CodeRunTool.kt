package nodellm.gateway

import nodellm.core.ModelTool

/**
 * The code tool: one model-facing name, `code.run`. It takes code with a language, or in a Work project the path of a project file
 * (the language then follows its extension). The earlier names stay accepted and each stays fixed to its language.
 */
object CodeRunTool {
    const val NAME = "code.run"
    val LEGACY: Map<String, String> = mapOf("code.execute" to "javascript", "python.execute" to "python")
    val NAMES: Set<String> = LEGACY.keys + NAME
    /** "project" is server-bound: it is present only for a project file run. */
    private val keys = setOf("code", "language", "path", "stdin", "project")

    /** Server-bound: the module frame of a project path run. The model cannot send it (shape refuses it). */
    const val MODULES = "modules"

    data class Request(val language: SandboxLanguage, val code: String, val modules: String = "")

    fun isCodeTool(tool: String): Boolean = tool in NAMES

    /** Admission checks. A path run is checked against its project and file name here; its content is read only when it runs. */
    fun validate(tool: String, arguments: Map<String, String>) {
        require(MODULES !in arguments) { "$NAME does not take a modules argument; the node adds project files to path runs." }
        if (tool == NAME && "path" in arguments) { shape(arguments); CodeRunSource.check(arguments) } else resolve(tool, arguments)
    }

    /** Checks the arguments against the registry and returns the language and code to run. Throws IllegalArgumentException for
     *  a caller mistake (the message names the fix) and ToolUnavailable when the language is compiled but turned off. */
    fun resolve(tool: String, arguments: Map<String, String>): Request {
        val modules = arguments[MODULES].orEmpty()
        val model = arguments - MODULES
        val legacy = LEGACY[tool]
        val language = if (legacy != null) {
            require(model.keys == setOf("code")) { "$tool takes only the code argument." }
            SandboxLanguages.find(legacy)!!
        } else {
            require(tool == NAME) { "Unknown code tool: $tool" }
            shape(model)
            require("code" in model) { "A project file path is loaded before it runs. Pass code with language here." }
            require("language" in model) { "$NAME needs language with code. Available languages: ${listing()}." }
            lookup(model.getValue("language"))
        }
        available(language)
        val code = model.getValue("code")
        require(code.toByteArray().size in 1..language.limits.sourceBytes) { "Code must be 1 to ${language.limits.sourceBytes} bytes for ${language.label}." }
        return Request(language, code, modules)
    }

    private fun shape(arguments: Map<String, String>) {
        require(arguments.keys.all { it in keys }) { "$NAME allows code or path, language and stdin only." }
        require(("code" in arguments) != ("path" in arguments)) {
            if ("code" in arguments) "$NAME needs exactly one of code or path, not both: pass path alone to run a saved Work project file, " +
                "or code with language and no path."
            else "$NAME needs exactly one of code or path: pass code with language, or path alone for a Work project file."
        }
        require(arguments["stdin"].isNullOrEmpty()) { "stdin is not supported yet by any language: leave it empty." }
    }

    /** Short model-facing notes per language; the full notes stay in [SandboxLanguage.note] for the admin view. */
    private val briefs = mapOf(
        "javascript" to "IEEE doubles; BigInt for exact integers.",
        "python" to "MicroPython 1.29. Exact integers. Stdlib subset: math, cmath, json, re, collections, random, struct, binascii, heapq, io (StringIO), pytest, unittest. " +
            "Files test_*.py or *_test.py run every test_ function (pytest and unittest styles).",
        "lua" to "Lua 5.4 base, string, table, math, utf8, coroutine; no require, files or network.",
        "sql" to "SQLite, a new empty in-memory database per run; separate statements with ';'.")

    /** Chat: code and language are both required, so the native schema says so. Work: code OR path, which the native
     *  schema cannot express as one required set, so every argument is optional and the descriptions state the two forms. */
    fun schema(inWork: Boolean = false): ModelTool {
        val languages = listing()
        val description = "Sandboxed run: no files or network, print() for output. " +
            (if (inWork) "Give code with language, or path alone to run a saved Work project file; never both. "
            else "Pass code with language. ") +
            SandboxLanguages.available().joinToString(" ") { "${it.label}: ${briefs[it.id] ?: it.note}" } + " " + limitSentence()
        val language = "Language id, one of: $languages. Required with code" +
            (if (inWork) "; with path the file extension selects it when left out." else ".")
        val more = listOfNotNull(
            "language" to language,
            "path".takeIf { inWork }?.let { "path" to "Project file path exactly as listed in the project files. Never send code with it; language is optional." },
            "stdin" to "Leave empty: no language reads standard input yet.")
        return ModelTool(NAME, description, "code", "Source code, at most ${sourceLimits()}. Pass it with language, not with path.", more,
            optional = if (inWork) setOf("code", "language", "path", "stdin") else setOf("stdin"))
    }

    /** The run limits in words: the model reads them here, only when the tool is offered. */
    fun limitSentence(): String {
        val limits = SandboxLanguages.all.first().limits
        return "Each run stops after ${limits.externalTimeoutMs / 1000} seconds, with ${limits.memoryBytes / (1024 * 1024)} MiB of memory, " +
            "${limits.outputBytes / 1024} KiB of output and ${limits.sourceBytes / 1024} KiB of source."
    }

    /** The schema offered for [name], or null when the name is not the offered code tool. Earlier names are not offered. */
    fun schemaFor(name: String, inWork: Boolean = false): ModelTool? = if (name == NAME) schema(inWork) else null

    /** Only code.run is listed to the UI and the model; the earlier names remain implemented in [resolve] and are not offered. */
    fun definitions(): List<ToolDefinition> {
        val reason = if (SandboxLanguages.available().isEmpty()) "No sandbox language is turned on" else "Available"
        return listOf(ToolDefinition(NAME, "Code execution", SandboxLanguages.available().isNotEmpty(), reason))
    }

    /** The real per-language source limits: one figure when they agree, otherwise one per language. */
    internal fun sourceLimits(): String {
        val limits = SandboxLanguages.available().associate { it.id to it.limits.sourceBytes }
        fun size(bytes: Int) = if (bytes % 1024 == 0) "${bytes / 1024} KiB" else "$bytes bytes"
        return when (limits.values.toSet().size) {
            0 -> "the limit of the language"
            1 -> size(limits.values.first())
            else -> limits.entries.joinToString(", ") { "${size(it.value)} for ${it.key}" }
        }
    }

    fun listing(): String = SandboxLanguages.available().joinToString(", ") { it.id }.ifEmpty { "none" }

    private fun lookup(name: String): SandboxLanguage = SandboxLanguages.find(name)
        ?: throw IllegalArgumentException("Unknown language '${name.take(32)}'. Available languages: ${listing()}.")

    internal fun available(language: SandboxLanguage) {
        if (!SandboxLanguages.isAvailable(language.id))
            throw ToolUnavailable("${language.label} is not available on this node. Available languages: ${listing()}.")
    }
}
