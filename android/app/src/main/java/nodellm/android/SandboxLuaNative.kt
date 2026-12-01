package nodellm.android

/** Loaded only by the isolated sandbox service; the Lua 5.4 VM gets no Java or host object. */
object SandboxLuaNative {
    init { System.loadLibrary("nodellm_lua") }
    external fun run(source: ByteArray, modules: ByteArray): String
}
