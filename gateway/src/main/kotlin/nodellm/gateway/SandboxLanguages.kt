package nodellm.gateway

/**
 * The sandbox language registry. To add a language: one [SandboxLanguage] entry here, one native adapter registered in
 * android SandboxRuntimes, and the test in SandboxRegistryChecks. Nothing else lists languages.
 */
object SandboxLanguages {
    private val standard = SandboxLimits(timeoutMs = 2000, externalTimeoutMs = 7000, memoryBytes = 16L * 1024 * 1024, outputBytes = 16384, sourceBytes = 32768)
    val all: List<SandboxLanguage> = listOf(
        SandboxLanguage("javascript", "JavaScript", "QuickJS 2026-06-04", setOf("js", "quickjs"), setOf("js"), standard, compiled = true, modules = true,
            markers = listOf(Regex("""(?m)^\s*(const|let|var)\s+\w+\s*="""), Regex("""(?m)^\s*function\s+\w+\s*\("""), Regex("""\bconsole\.log\(""")),
            note = "Numbers are IEEE doubles; use BigInt for exact integers."),
        SandboxLanguage("python", "Python", "MicroPython 1.29.0", setOf("py", "micropython"), setOf("py"), standard, compiled = true, modules = true,
            markers = listOf(Regex("""(?m)^\s*import\s+[\w.]+(\s+as\s+\w+)?\s*$"""), Regex("""(?m)^\s*from\s+[\w.]+\s+import\b"""),
                Regex("""(?m)^\s*def\s+\w+\s*\([^)]*\)\s*:\s*$"""), Regex("""(?m)^\s*(class\s+\w+.*|elif\b.*|for\s+\w+\s+in\s+.*):\s*$"""),
                Regex("""(?m)^\s*print\s+[^(\s=]""")),
            note = "Integers are exact. Importable modules: math, cmath, json, re, collections, random, struct, binascii, heapq, io (StringIO only), pytest, unittest. No os, sys, time, files or network. Files named test_*.py or *_test.py run like pytest: every test_ function and every test* method of a unittest.TestCase is called, so do not call them yourself; pytest-style and unittest-style tests both work (raises, approx, fail, skip; TestCase, assert methods, skipTest, unittest.skip). Take today's date from the system prompt."),
        SandboxLanguage("lua", "Lua", "Lua 5.4.9", emptySet(), setOf("lua"), standard, compiled = true, modules = true,
            markers = listOf(Regex("""(?m)^\s*local\s+\w+"""), Regex("""(?m)\bthen\s*$"""), Regex("""(?m)^\s*end\s*$""")),
            note = "Libraries: base (no require, dofile, loadfile), string, table, math, utf8, coroutine, os.time, os.clock, os.date, io.read and io.write. No files, network or processes; use print() for output."),
        SandboxLanguage("sql", "SQL", "SQLite 3.54.1", setOf("sqlite"), setOf("sql"), standard, compiled = true,
            markers = listOf(Regex("""(?im)^\s*(select|insert\s+into|create\s+table|update\s+\w+\s+set|delete\s+from)\b""")),
            note = "Each run opens a new empty in-memory database; nothing persists between runs, so create tables in the same code. Separate statements with semicolons; each result set prints a header line and rows as 'a | b'. No files or network."))
    private val byName: Map<String, SandboxLanguage> = all.flatMap { language -> (setOf(language.id) + language.aliases).map { it to language } }.toMap()
    init { require(byName.size == all.sumOf { 1 + it.aliases.size }) { "Sandbox language names must be unique" } }

    @Volatile private var disabled: Set<String> = emptySet()
    /** Called with the full set of disabled ids after each admin change, so the phone can persist it. */
    @Volatile var onChange: (Set<String>) -> Unit = {}

    /** Language for an id or alias, case-insensitive; null when unknown. */
    fun find(name: String): SandboxLanguage? = byName[name.trim().lowercase()]
    /** Language for a file name by extension, or null when no language owns it. */
    fun byFileName(path: String): SandboxLanguage? {
        val name = path.substringAfterLast('/')
        if ('.' !in name) return null
        val extension = name.substringAfterLast('.').lowercase()
        return all.firstOrNull { extension in it.extensions }
    }
    /** Null when [adapterIds] are exactly the compiled languages; otherwise what is missing or extra, for the startup diagnostic. */
    fun adapterMismatch(adapterIds: Set<String>): String? {
        val compiled = all.filter { it.compiled }.map { it.id }.toSet()
        val missing = compiled - adapterIds; val extra = adapterIds - compiled
        if (missing.isEmpty() && extra.isEmpty()) return null
        return "Sandbox adapters differ from the registry: no adapter for ${missing.sorted()}, adapter without compiled language ${extra.sorted()}."
    }
    /** Compiled in and turned on by the master: the only languages that may run. */
    fun available(): List<SandboxLanguage> = all.filter { it.compiled && it.id !in disabled }
    fun isAvailable(id: String): Boolean = available().any { it.id == id }
    fun restore(disabledIds: Set<String>) { disabled = disabledIds.intersect(all.map { it.id }.toSet()) }
    /** Master-only switch; the caller must check the actor. Unknown ids are rejected, and an uncompiled language cannot be enabled. */
    fun setEnabled(id: String, enabled: Boolean): Set<String> {
        val language = all.firstOrNull { it.id == id } ?: throw IllegalArgumentException("Unknown language: $id")
        require(enabled.not() || language.compiled) { "${language.label} is not compiled into this node." }
        disabled = if (enabled) disabled - id else disabled + id
        onChange(disabled)
        return disabled
    }
    /** Admin view: one map per language, with the state the model would see. */
    fun describe(): List<Map<String, Any>> = all.map { language -> mapOf("id" to language.id, "label" to language.label,
        "runtime" to language.runtime, "aliases" to language.aliases.sorted(), "extensions" to language.extensions.sorted(),
        "compiled" to language.compiled, "enabled" to (language.id !in disabled), "available" to isAvailable(language.id),
        "timeoutMs" to language.limits.timeoutMs, "memoryBytes" to language.limits.memoryBytes,
        "outputBytes" to language.limits.outputBytes, "sourceBytes" to language.limits.sourceBytes, "note" to language.note) }
}
