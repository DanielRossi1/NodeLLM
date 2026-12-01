package nodellm.android

import nodellm.gateway.SandboxLanguages

/**
 * Native adapters, one entry per compiled language id. Each adapter takes UTF-8 source and returns the native protocol text
 * (see SandboxResult in the gateway). An id must be compiled in SandboxLanguages before it is listed here.
 */
object SandboxRuntimes {
    private val adapters: Map<String, (ByteArray, ByteArray) -> String> = mapOf(
        "javascript" to { source, modules -> SandboxNative.run(source, modules) },
        "python" to { source, modules -> SandboxPythonNative.run(source, modules) },
        "lua" to { source, modules -> SandboxLuaNative.run(source, modules) },
        "sql" to { source, _ -> SandboxSqliteNative.run(source) })

    /** Runs [languageId] in its isolated native runtime; unknown or uncompiled ids get a protocol error, never a crash. */
    fun run(languageId: String, source: ByteArray, modules: ByteArray = ByteArray(0)): String {
        val adapter = adapters[languageId] ?: return "ERROR\nSandbox language unavailable"
        return adapter(source, modules)
    }

    /** True when every compiled language has a native adapter; checked at startup by the service. */
    fun matchesRegistry(): Boolean = adapters.keys == SandboxLanguages.all.filter { it.compiled }.map { it.id }.toSet()
}
