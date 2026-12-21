package nodellm.core

import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.io.File
import java.security.MessageDigest
import java.util.UUID

data class LocalModel(val id: String, val fileName: String, val displayName: String, val bytes: Long, val sha256: String,
                      val descriptor: ModelDescriptor, val createdAt: Long, val repository: String? = null,
                      val revision: String? = null, val remotePath: String? = null, val license: String? = null,
                      /** Version of the metadata reader that produced [descriptor]; records below [ModelRegistry.DESCRIPTOR_VERSION] are re-read. */
                      val descriptorVersion: Int = 0)

/** Registry and weight files belong to the node, never to caller-supplied filesystem paths. */
open class ModelRegistry(val directory: File, private val deleteWeights: (File) -> Boolean = { it.delete() },
                    private val inspect: (File) -> ModelDescriptor = { ModelDescriptor.describe(it) }) {
    private val gson = Gson()
    private val registry = File(directory, "library.json")
    private val refresh = ModelDescriptorRefresh(directory, inspect)
    /** Guards the cache and every library.json write. Weight reads and hashing never run while it is held. */
    private val lock = Any()
    /** Parsed library.json with the length and time it had when read; a file changed on disk is read again. */
    private var cache: Pair<Pair<Long, Long>, List<LocalModel>>? = null
    /** Records as stored. Memory is used only while the file is unchanged; every save invalidates it. */
    /** Recovery runs on every read, cached or not: a journaled deletion must be undone before the library is listed. */
    private fun records(): List<LocalModel> = synchronized(lock) {
        if (!registry.exists()) return@synchronized emptyList()
        val stamp = registry.length() to registry.lastModified()
        val list = cache?.takeIf { it.first == stamp }?.second ?: readRecords().also { cache = stamp to it }
        recoverDeletions(list); list
    }
    private fun readRecords(): List<LocalModel> = ModelData.read(registry,ModelDataResource.LIBRARY,262_144) { text ->
        val list=gson.fromJson<MutableList<LocalModel>?>(text,object : TypeToken<MutableList<LocalModel>>() {}.type)
        require(list!=null && list.size<=100 && list.all { valid(it) }) { "Invalid model registry" }
        require(list.map { it.id }.distinct().size==list.size && list.map { it.fileName }.distinct().size==list.size)
        list
    }
    private fun valid(model: LocalModel): Boolean = runCatching {
        UUID.fromString(model.id); require(ModelFileNames.LIBRARY.matches(model.fileName))
        require(model.sha256.matches(Regex("[a-f0-9]{64}")) && model.bytes > 0 && model.createdAt >= 0)
        require(model.displayName.length <= 200)
        val descriptor=model.descriptor
        require(descriptor.bytes > 0 && descriptor.quantization.length in 1..64)
        require(descriptor.declaredInputs.size <= 4 && descriptor.declaredInputs.all { it in setOf("text","images","audio","video") })
        require(descriptor.contextLength == null || descriptor.contextLength > 0)
        true
    }.getOrDefault(false)
    /** Caller holds [lock]. The write is atomic (partial file, fsync, rename); the cache is dropped so the next read is the stored one. */
    private fun save(records: List<LocalModel>) {
        check(directory.isDirectory || directory.mkdirs())
        val bytes = gson.toJson(records).toByteArray(); require(bytes.size <= 262144) { "Registry exceeds its storage limit" }
        AtomicWrite.write(registry, bytes, "Could not save the model library", File(directory, "library.partial"))
        cache = null
    }
    /** A rename journals deletion: before manifest commit restore, after commit remove only this tombstone. */
    private fun recoverDeletions(records: List<LocalModel>) {
        directory.listFiles()?.filter { it.name.matches(Regex("model-[a-f0-9-]+\\.(gguf|bin)\\.deleting")) }?.forEach { pending ->
            val original=File(directory,pending.name.removeSuffix(".deleting"))
            if(records.any { it.fileName==original.name }) check(!original.exists() && pending.renameTo(original)) { "Could not recover model deletion" }
            else check(deleteWeights(pending)) { "Could not finish deleting model weights; retry after checking storage" }
        }
    }
    open fun list(): List<LocalModel> {
        val current = records()
        // Weights are read here, outside the lock; a result is saved only if the library did not change meanwhile.
        val fresh = refresh.refreshed(current)
        if (fresh != current) synchronized(lock) { if (records() === current) runCatching { save(fresh) } }
        return fresh.filter { File(directory, it.fileName).isFile }.map(refresh::withHybridLayout)
    }
    fun get(id: String): LocalModel = list().find { it.id == id } ?: throw IllegalArgumentException("Local model unavailable")
    fun file(id: String): File = File(directory, get(id).fileName)
    /** Hashing and header reading run before the lock; the lock covers only the check and the save. */
    fun register(file: File, displayName: String, sha256: String? = null, repository: String? = null,
                 revision: String? = null, remotePath: String? = null, license: String? = null): LocalModel {
        require(file.canonicalFile.parentFile == directory.canonicalFile && file.isFile && ModelFileNames.LIBRARY.matches(file.name))
        records().find { it.fileName == file.name }?.let { return it }
        check(records().size < 100) { "The library already contains 100 models" }
        val model = LocalModel(UUID.randomUUID().toString(), file.name, displayName.take(200), file.length(), sha256 ?: digest(file),
            ModelDescriptor.describe(file), System.currentTimeMillis(), repository, revision, remotePath, license, DESCRIPTOR_VERSION)
        require(valid(model))
        return synchronized(lock) {
            val existing = records()
            existing.find { it.fileName == file.name }?.let { return@synchronized it }
            check(existing.size < 100) { "The library already contains 100 models" }
            save(existing + model); model
        }
    }
    fun remove(id: String) {
        synchronized(lock) {
            val model = get(id)
            val original=records();val weights=File(directory,model.fileName);val pending=File(directory,"${model.fileName}.deleting")
            check(!pending.exists() && weights.renameTo(pending)) { "Could not prepare model deletion; no model was removed" }
            var committed=false
            try {
                save(original.filter { it.id!=id }); committed=true
                if(!deleteWeights(pending)) {
                    save(original); committed=false
                    check(pending.renameTo(weights)) { "Deletion failed; model recovery is pending" }
                    error("Could not delete model weights; the model remains in the library for retry")
                }
            } catch(error: Exception) {
                if(!committed && pending.exists() && !weights.exists()) pending.renameTo(weights)
                throw error
            }
        }
    }
    fun byFile(name: String): LocalModel? = list().find { it.fileName == name }
    /** Weights no record owns: an interrupted import (`.new`) or a copy never registered. A download's `.partial` and a
     *  deletion's `.deleting` journal are excluded: their owners recover them. Listing never deletes anything. */
    fun unregistered(): List<File> {
        val known = records().map { it.fileName }.toSet()
        return (directory.listFiles() ?: emptyArray()).filter { it.isFile && (it.name.matches(Regex("model-[a-f0-9-]+\\.(gguf|bin)\\.new")) ||
            ModelFileNames.LIBRARY.matches(it.name) && it.name !in known) }.sortedBy { it.name }
    }
    /** Deletes only the named files that are still unregistered now; anything registered meanwhile is kept. */
    fun removeUnregistered(names: Set<String>): Long = synchronized(lock) {
        val current = unregistered().associateBy { it.name }; var freed = 0L
        for (name in names) { val file = current[name] ?: continue; val bytes = file.length(); check(file.delete()) { "Could not delete $name" }; freed += bytes }
        freed
    }
    companion object {
        /** Metadata reader version. Increase it when [ModelDescriptor.inspect] changes what it derives from the same header,
         *  or when a persisted descriptor field is added (RegistryShapeChecks pins the stored field set to this version).
         *  v8: embeddingLength, projectionDim and projectorType (vision projector association).
         *  v9: attentionHeads and vocabularySize (compute-buffer estimate), StreamLayout tensorBytes and repeatsBlocks (page-cache plan), qwen3vl KV layout.
         *  v10: imageFamily (single-file diffusion kind from tensor structure).
         *  v11: quantisation labels only. v12: speech (whisper.cpp ggml .bin) descriptor from the ggml header. */
        const val DESCRIPTOR_VERSION = 12
        fun digest(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input -> val buffer = ByteArray(262_144); while (true) { val count = input.read(buffer); if (count < 0) break; digest.update(buffer, 0, count) } }
            return digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
        }
    }
}
