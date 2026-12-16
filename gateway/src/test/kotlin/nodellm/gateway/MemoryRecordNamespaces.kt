package nodellm.gateway

import nodellm.core.RecordNames
import nodellm.core.RecordNamespaces
import nodellm.core.RecordStore

/** Test fake of the storage port: records live in maps, so domain checks run without any filesystem. */
internal class MemoryRecordNamespaces : RecordNamespaces {
    private val namespaces = mutableMapOf<String, MutableMap<String, ByteArray>>()
    override fun names(): List<String> = namespaces.keys.toList()
    override fun has(namespace: String): Boolean = namespaces.containsKey(RecordNames.checked(namespace))
    override fun create(namespace: String): Boolean {
        if (!has(namespace)) namespaces[RecordNames.checked(namespace)] = mutableMapOf()
        return true
    }
    override fun delete(namespace: String): Boolean = namespaces.remove(RecordNames.checked(namespace)) != null
    override fun open(namespace: String): RecordStore = MemoryRecordStore(namespace, namespaces)
}

private class MemoryRecordStore(namespace: String, private val namespaces: MutableMap<String, MutableMap<String, ByteArray>>) : RecordStore {
    private val name = RecordNames.checked(namespace)
    private val records: MutableMap<String, ByteArray>? get() = namespaces[name]
    override fun create(): Boolean { namespaces.getOrPut(name) { mutableMapOf() }; return true }
    override fun names(): List<String>? = records?.keys?.toList()
    override fun exists(name: String): Boolean = records?.containsKey(RecordNames.checked(name)) == true
    override fun length(name: String): Long? = records?.get(RecordNames.checked(name))?.size?.toLong()
    override fun read(name: String): ByteArray? = records?.get(RecordNames.checked(name))?.copyOf()
    override fun writeAtomic(name: String, bytes: ByteArray, failure: String, stage: (String) -> Unit) {
        RecordNames.checked(name)
        val target = checkNotNull(records) { "Could not write conversation journal: $name" }
        stage("write"); stage("rename")
        target[name] = bytes.copyOf()
        stage("committed")
    }
    override fun delete(name: String): Boolean = records?.remove(RecordNames.checked(name)) != null
}
