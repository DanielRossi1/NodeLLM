package nodellm.android

/** Loaded only by the isolated sandbox service; SQLite runs on a fresh in-memory database per call. */
object SandboxSqliteNative {
    init { System.loadLibrary("nodellm_sqlite") }
    external fun run(source: ByteArray): String
}
