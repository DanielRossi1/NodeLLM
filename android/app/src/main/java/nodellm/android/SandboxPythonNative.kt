package nodellm.android

/** Loaded only by the isolated sandbox service; no Java or host object is given to the VM. */
object SandboxPythonNative {
    init { System.loadLibrary("nodellm_python") }
    external fun run(source: ByteArray, modules: ByteArray): String
}
