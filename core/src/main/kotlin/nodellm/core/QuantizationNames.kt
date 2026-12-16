package nodellm.core

/**
 * Quantisation names from the vendored llama.cpp: the llama_ftype values of include/llama.h (general.file_type) and the
 * ggml_type values of ggml/include/ggml.h (tensor types). Single source of truth for every label shown for a GGUF.
 */
object QuantizationNames {
    /** llama_ftype (general.file_type); retired values 4-6 and 33-35 are absent and read as unknown. */
    private val fileTypes = mapOf(0 to "F32", 1 to "F16", 2 to "Q4_0", 3 to "Q4_1", 7 to "Q8_0", 8 to "Q5_0", 9 to "Q5_1",
        10 to "Q2_K", 11 to "Q3_K_S", 12 to "Q3_K_M", 13 to "Q3_K_L", 14 to "Q4_K_S", 15 to "Q4_K_M", 16 to "Q5_K_S",
        17 to "Q5_K_M", 18 to "Q6_K", 19 to "IQ2_XXS", 20 to "IQ2_XS", 21 to "Q2_K_S", 22 to "IQ3_XS", 23 to "IQ3_XXS",
        24 to "IQ1_S", 25 to "IQ4_NL", 26 to "IQ3_S", 27 to "IQ3_M", 28 to "IQ2_S", 29 to "IQ2_M", 30 to "IQ4_XS",
        31 to "IQ1_M", 32 to "BF16", 36 to "TQ1_0", 37 to "TQ2_0", 38 to "MXFP4_MOE", 39 to "NVFP4", 40 to "Q1_0", 41 to "Q2_0")

    /** ggml_type of the tensors (ggml.h); only the types a GGUF tensor table can name. */
    private val tensorTypes = mapOf(0 to "F32", 1 to "F16", 2 to "Q4_0", 3 to "Q4_1", 6 to "Q5_0", 7 to "Q5_1", 8 to "Q8_0",
        9 to "Q8_1", 10 to "Q2_K", 11 to "Q3_K", 12 to "Q4_K", 13 to "Q5_K", 14 to "Q6_K", 15 to "Q8_K", 16 to "IQ2_XXS",
        17 to "IQ2_XS", 18 to "IQ3_XXS", 19 to "IQ1_S", 20 to "IQ4_NL", 21 to "IQ3_S", 22 to "IQ2_S", 23 to "IQ4_XS",
        24 to "I8", 25 to "I16", 26 to "I32", 27 to "I64", 28 to "F64", 29 to "IQ1_M", 30 to "BF16", 34 to "TQ1_0",
        35 to "TQ2_0", 39 to "MXFP4", 40 to "NVFP4", 41 to "Q1_0", 42 to "Q2_0")

    fun fileTypeName(fileType: Int): String? = fileTypes[fileType]
    fun tensorTypeName(tensorType: Int): String? = tensorTypes[tensorType]

    /**
     * Label of a GGUF's quantisation: the declared file type when it is known, else the dominant weight tensor type,
     * else an explicit "Unknown quantisation" that names the undeclared or unrecognised file type.
     */
    fun label(fileType: Int?, dominantTensorType: Int?): String =
        fileType?.let { fileTypeName(it) } ?: dominantTensorType?.let { tensorTypeName(it) }
            ?: if (fileType == null) "Unknown quantisation" else "Unknown quantisation (type $fileType)"
}
