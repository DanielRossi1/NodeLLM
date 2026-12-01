package nodellm.core

import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Reads weights for stale descriptors and recurrent layouts. These reads touch the GGUF header and run without the
 * registry lock: a listing never blocks writers or other listings while a header is parsed.
 */
internal class ModelDescriptorRefresh(private val directory: File, private val inspect: (File) -> ModelDescriptor) {
    /** Weights whose re-read failed, with their length and time then: they are read again only once they change. */
    private val unreadable = ConcurrentHashMap<String, Pair<Long, Long>>()
    /** Hybrid layouts read from the header, per file version: ModelDescriptor.hybrid is transient, so saved records lack it. */
    private val hybridLayouts = ConcurrentHashMap<String, Pair<Pair<Long, Long>, HybridLayout>>()

    /** Descriptors saved by an older reader (for example before a memory-estimate architecture was supported) are read again
     *  from the weights, so a stale "unknown layout" never outlives the app update that fixes it. */
    fun refreshed(current: List<LocalModel>): List<LocalModel> = current.map { model ->
        val file = File(directory, model.fileName)
        val stamp = file.length() to file.lastModified()
        if (model.descriptorVersion >= ModelRegistry.DESCRIPTOR_VERSION || !file.isFile || unreadable[model.fileName] == stamp) model
        else runCatching { model.copy(descriptor = inspect(file), descriptorVersion = ModelRegistry.DESCRIPTOR_VERSION) }
            .onSuccess { unreadable.remove(model.fileName) }
            .getOrElse { unreadable[model.fileName] = stamp; model }
    }

    /** Re-derives the recurrent layout of a stored hybrid record; an unreadable header yields UNKNOWN, never a smaller guess. */
    fun withHybridLayout(model: LocalModel): LocalModel {
        val descriptor = model.descriptor
        if (descriptor.hybrid != null || descriptor.architecture !in HybridLayout.ARCHITECTURES) return model
        val file = File(directory, model.fileName); val stamp = file.length() to file.lastModified()
        val layout = hybridLayouts[model.fileName]?.takeIf { it.first == stamp }?.second ?: runCatching { inspect(file).hybrid ?: HybridLayout(0, 0) }
            .getOrDefault(HybridLayout.UNKNOWN).also { hybridLayouts[model.fileName] = stamp to it }
        return model.copy(descriptor = descriptor.copy(hybrid = layout))
    }
}
