package nodellm.core

/**
 * Port for named byte records of one namespace. Names are single relative segments (see [RecordNames]);
 * adapters decide the physical layout. A write replaces a record as one commit: a reader sees the old or the new bytes.
 */
interface RecordStore {
    /** Creates the namespace when it is missing; false when it could not be created. Writes into a missing namespace fail. */
    fun create(): Boolean

    /** Names of the entries in this namespace, or null when the namespace does not exist. */
    fun names(): List<String>?
    fun exists(name: String): Boolean

    /** Size in bytes of an existing record, or null when there is none. */
    fun length(name: String): Long?
    fun read(name: String): ByteArray?

    /**
     * Replaces the record atomically; [failure] is the message of a commit that cannot complete. [stage] observes the
     * commit steps ("write", "sync", "rename", "committed") so callers can inject faults in tests.
     */
    fun writeAtomic(name: String, bytes: ByteArray, failure: String, stage: (String) -> Unit = {})

    /** Removes the record; false when it does not exist or could not be removed. */
    fun delete(name: String): Boolean
}

/** The namespaces under one store root, one per owner. [open] is a handle and does not require the namespace to exist. */
interface RecordNamespaces {
    /** Names of the namespaces directly under the root. */
    fun names(): List<String>
    fun has(namespace: String): Boolean

    /** Creates the namespace when it is missing; false when it could not be created. */
    fun create(namespace: String): Boolean

    /** Removes the namespace and every record in it; false when the removal failed. */
    fun delete(namespace: String): Boolean
    fun open(namespace: String): RecordStore
}

/** Validates record and namespace names: one relative segment without separators or traversal. */
object RecordNames {
    private val valid = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,199}")

    fun checked(name: String): String {
        require(valid.matches(name)) { "Invalid record name" }
        return name
    }
}
