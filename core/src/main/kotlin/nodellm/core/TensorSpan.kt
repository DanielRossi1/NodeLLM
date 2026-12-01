package nodellm.core

/** One entry of a GGUF tensor table: name, ggml type code and dimensions. Only sizes are kept, never tensor data. */
data class TensorSpan(val name: String, val type: Int, val dims: List<Long>) {
    /** Bytes stored in the file, or null when the type is not in [GgmlTypes]. */
    val bytes: Long? get() = GgmlTypes.bytes(type, dims)
}

/** ggml block layout (elements and bytes per block) of the tensor types NodeLLM can size; others stay unknown. */
object GgmlTypes {
    private val blocks = mapOf(
        0 to (1L to 4L), 1 to (1L to 2L), 2 to (32L to 18L), 3 to (32L to 20L), 6 to (32L to 22L), 7 to (32L to 24L),
        8 to (32L to 34L), 9 to (32L to 36L), 10 to (256L to 84L), 11 to (256L to 110L), 12 to (256L to 144L),
        13 to (256L to 176L), 14 to (256L to 210L), 15 to (256L to 292L), 24 to (1L to 1L), 25 to (1L to 2L),
        26 to (1L to 4L), 27 to (1L to 8L), 28 to (1L to 8L), 30 to (1L to 2L))

    /** Total bytes for [dims]; null for an unknown type, an empty or non-positive shape, or a size that is not whole blocks. */
    fun bytes(type: Int, dims: List<Long>): Long? = runCatching {
        val (elements, size) = blocks[type] ?: return null
        require(dims.isNotEmpty() && dims.all { it > 0 })
        val count = dims.fold(1L) { total, dimension -> Math.multiplyExact(total, dimension) }
        require(count % elements == 0L)
        Math.multiplyExact(count / elements, size)
    }.getOrNull()
}
