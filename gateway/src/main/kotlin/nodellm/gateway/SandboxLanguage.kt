package nodellm.gateway

/** Limits a sandbox language promises. Native code enforces the in-process ones; the external timeout is enforced by the phone. */
data class SandboxLimits(val timeoutMs: Long, val externalTimeoutMs: Long, val memoryBytes: Long, val outputBytes: Int, val sourceBytes: Int)

/**
 * One language of the sandbox registry, described as data only. [compiled] is true only when its native runtime is linked into
 * the APK and verified on the target; a language with compiled = false is never offered to the model or to Work.
 * [markers] recognise source written in this language, so a wrong-language SyntaxError can name the right one.
 */
data class SandboxLanguage(val id: String, val label: String, val runtime: String, val aliases: Set<String>, val extensions: Set<String>,
                           val limits: SandboxLimits, val compiled: Boolean, val markers: List<Regex>, val note: String,
                           /** True when a Work path run can import other project files of this language (see SandboxModules). */
                           val modules: Boolean = false)
