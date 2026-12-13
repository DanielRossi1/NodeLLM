package nodellm.core

/** Single-file diffusion GGUFs carry no general.architecture: the kind comes from tensor-name structure. */
fun main() {
    fun stream(vararg names: String) = StreamAccumulator().also { acc -> names.forEach { acc.add(TensorSpan(it, 2, listOf(1L))) } }
    fun image(vararg names: String) = ModelDescriptor.fromMetadata(mapOf("tensorStream" to stream(*names)), 1L)
    val sd1 = image("model.diffusion_model.input_blocks.0.0.weight", "cond_stage_model.transformer.text_model.embeddings.position_embedding.weight", "first_stage_model.decoder.conv_in.weight")
    check(sd1.imageFamily == "sd1" && sd1.isImageModel) { "SD1 single-file tensors read as sd1, got ${sd1.imageFamily}" }
    val sdxl = image("model.diffusion_model.input_blocks.0.0.weight", "cond_stage_model.clip_g.transformer.embeddings.position_embedding.weight", "cond_stage_model.clip_l.transformer.embeddings.position_embedding.weight", "first_stage_model.decoder.conv_in.weight")
    check(sdxl.imageFamily == "sdxl" && sdxl.isImageModel) { "clip_g tensor reads as sdxl, got ${sdxl.imageFamily}" }
    // Published SDXL GGUFs name the second encoder cond_stage_model.1.* (verified on file headers); SD1.5 has only cond_stage_model.transformer.*.
    val sdxlNumbered = image("model.diffusion_model.input_blocks.0.0.weight", "cond_stage_model.transformer.text_model.embeddings.position_embedding.weight", "cond_stage_model.1.transformer.embeddings.position_embedding.weight", "first_stage_model.decoder.conv_in.weight")
    check(sdxlNumbered.imageFamily == "sdxl") { "numbered second encoder reads as sdxl, got ${sdxlNumbered.imageFamily}" }
    val text = image("token_embd.weight", "blk.0.attn_q.weight", "output_norm.weight")
    check(text.imageFamily == null && !text.isImageModel) { "plain LLM tensors stay text models" }
    val partial = image("model.diffusion_model.input_blocks.0.0.weight", "cond_stage_model.transformer.text_model.embeddings.position_embedding.weight")
    check(partial.imageFamily == null) { "missing VAE tensors are not an image model" }
    println("Image model descriptor checks passed: sd1/sdxl tensor structure, plain and partial files stay text")
}
