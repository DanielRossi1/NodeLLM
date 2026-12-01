#pragma once
// Writes a small random-weight llama GGUF (F32 weights, SPM vocabulary) for host equivalence tests. Not a product path.
#include "ggml.h"
#include "gguf.h"
#include <cstdint>
#include <random>
#include <stdexcept>
#include <string>
#include <vector>

struct TinyLlamaShape {
    uint32_t vocab = 32, embd = 64, heads = 4, kv_heads = 2, ff = 128, layers = 6, ctx = 128;
    uint32_t head_dim() const { return embd / heads; }
    uint32_t kv_dim() const { return kv_heads * head_dim(); }
};

namespace tiny_detail {
struct Writer {
    ggml_context *context;
    gguf_context *meta;
    std::mt19937 random{1234};
    void tensor(const std::string &name, int64_t n0, int64_t n1, float scale, float offset) {
        ggml_tensor *value = n1 > 0 ? ggml_new_tensor_2d(context, GGML_TYPE_F32, n0, n1) : ggml_new_tensor_1d(context, GGML_TYPE_F32, n0);
        ggml_set_name(value, name.c_str());
        std::uniform_real_distribution<float> draw(-scale, scale);
        float *data = static_cast<float *>(value->data);
        for (int64_t i = 0; i < ggml_nelements(value); ++i) data[i] = offset + draw(random);
        gguf_add_tensor(meta, value);
    }
    void tensor3(const std::string &name, int64_t n0, int64_t n1, int64_t n2, float scale) {
        ggml_tensor *value = ggml_new_tensor_3d(context, GGML_TYPE_F32, n0, n1, n2);
        ggml_set_name(value, name.c_str());
        std::uniform_real_distribution<float> draw(-scale, scale);
        float *data = static_cast<float *>(value->data);
        for (int64_t i = 0; i < ggml_nelements(value); ++i) data[i] = draw(random);
        gguf_add_tensor(meta, value);
    }
};
} // namespace tiny_detail

/** Small SPM vocabulary (ids 0..vocab-1) shared by the tiny writers. */
inline void set_tiny_tokenizer(gguf_context *meta, uint32_t vocab_size) {
    gguf_set_val_str(meta, "tokenizer.ggml.model", "llama");
    std::vector<std::string> pieces;
    std::vector<const char *> views;
    std::vector<float> scores(vocab_size, 0.0f);
    std::vector<int32_t> types(vocab_size, 1);
    for (uint32_t i = 0; i < vocab_size; ++i) pieces.push_back("t" + std::to_string(i));
    for (const auto &piece : pieces) views.push_back(piece.c_str());
    gguf_set_arr_str(meta, "tokenizer.ggml.tokens", views.data(), views.size());
    gguf_set_arr_data(meta, "tokenizer.ggml.scores", GGUF_TYPE_FLOAT32, scores.data(), scores.size());
    gguf_set_arr_data(meta, "tokenizer.ggml.token_type", GGUF_TYPE_INT32, types.data(), types.size());
    gguf_set_val_u32(meta, "tokenizer.ggml.bos_token_id", 1);
    gguf_set_val_u32(meta, "tokenizer.ggml.eos_token_id", 2);
    gguf_set_val_u32(meta, "tokenizer.ggml.unknown_token_id", 0);
}

/** Writes `path` and returns its path; throws when the file cannot be written. */
inline std::string write_tiny_llama(const std::string &path, const TinyLlamaShape &shape) {
    ggml_context *context = ggml_init(ggml_init_params{64u << 20, nullptr, false});
    if (!context) throw std::runtime_error("tiny model context");
    tiny_detail::Writer writer{context, gguf_init_empty()};
    gguf_context *meta = writer.meta;
    gguf_set_val_str(meta, "general.architecture", "llama");
    gguf_set_val_u32(meta, "llama.context_length", shape.ctx);
    gguf_set_val_u32(meta, "llama.embedding_length", shape.embd);
    gguf_set_val_u32(meta, "llama.block_count", shape.layers);
    gguf_set_val_u32(meta, "llama.feed_forward_length", shape.ff);
    gguf_set_val_u32(meta, "llama.attention.head_count", shape.heads);
    gguf_set_val_u32(meta, "llama.attention.head_count_kv", shape.kv_heads);
    gguf_set_val_u32(meta, "llama.rope.dimension_count", shape.head_dim());
    gguf_set_val_f32(meta, "llama.attention.layer_norm_rms_epsilon", 1e-5f);
    set_tiny_tokenizer(meta, shape.vocab);
    const int64_t e = shape.embd, v = shape.vocab, f = shape.ff, kv = shape.kv_dim();
    writer.tensor("token_embd.weight", e, v, 0.2f, 0.0f);
    writer.tensor("output_norm.weight", e, 0, 0.05f, 1.0f);
    writer.tensor("output.weight", e, v, 0.2f, 0.0f);
    for (uint32_t layer = 0; layer < shape.layers; ++layer) {
        const std::string p = "blk." + std::to_string(layer) + ".";
        writer.tensor(p + "attn_norm.weight", e, 0, 0.05f, 1.0f);
        writer.tensor(p + "attn_q.weight", e, e, 0.15f, 0.0f);
        writer.tensor(p + "attn_k.weight", e, kv, 0.15f, 0.0f);
        writer.tensor(p + "attn_v.weight", e, kv, 0.15f, 0.0f);
        writer.tensor(p + "attn_output.weight", e, e, 0.15f, 0.0f);
        writer.tensor(p + "ffn_norm.weight", e, 0, 0.05f, 1.0f);
        writer.tensor(p + "ffn_gate.weight", e, f, 0.15f, 0.0f);
        writer.tensor(p + "ffn_up.weight", e, f, 0.15f, 0.0f);
        writer.tensor(p + "ffn_down.weight", f, e, 0.15f, 0.0f);
    }
    const bool written = gguf_write_to_file(meta, path.c_str(), false);
    gguf_free(meta);
    ggml_free(context);
    if (!written) throw std::runtime_error("tiny model cannot be written: " + path);
    return path;
}

/** OLMoE-shaped mixture of experts: routed experts (ffn_*_exps), a router and QK norms; MHA so k/v dims equal embd. */
struct TinyMoeShape {
    uint32_t vocab = 32, embd = 64, heads = 4, ff = 32, layers = 4, experts = 4, experts_used = 2, ctx = 128;
};

/** Writes an "olmoe" GGUF with random F32 weights for host tests. Not a product path. */
inline std::string write_tiny_moe(const std::string &path, const TinyMoeShape &shape) {
    ggml_context *context = ggml_init(ggml_init_params{64u << 20, nullptr, false});
    if (!context) throw std::runtime_error("tiny moe context");
    tiny_detail::Writer writer{context, gguf_init_empty()};
    gguf_context *meta = writer.meta;
    gguf_set_val_str(meta, "general.architecture", "olmoe");
    gguf_set_val_u32(meta, "olmoe.context_length", shape.ctx);
    gguf_set_val_u32(meta, "olmoe.embedding_length", shape.embd);
    gguf_set_val_u32(meta, "olmoe.block_count", shape.layers);
    gguf_set_val_u32(meta, "olmoe.feed_forward_length", shape.ff);
    gguf_set_val_u32(meta, "olmoe.attention.head_count", shape.heads);
    gguf_set_val_u32(meta, "olmoe.attention.head_count_kv", shape.heads);
    gguf_set_val_u32(meta, "olmoe.expert_count", shape.experts);
    gguf_set_val_u32(meta, "olmoe.expert_used_count", shape.experts_used);
    gguf_set_val_f32(meta, "olmoe.attention.layer_norm_rms_epsilon", 1e-5f);
    set_tiny_tokenizer(meta, shape.vocab);
    const int64_t e = shape.embd, v = shape.vocab, f = shape.ff, n = shape.experts;
    writer.tensor("token_embd.weight", e, v, 0.2f, 0.0f);
    writer.tensor("output_norm.weight", e, 0, 0.05f, 1.0f);
    writer.tensor("output.weight", e, v, 0.2f, 0.0f);
    for (uint32_t layer = 0; layer < shape.layers; ++layer) {
        const std::string p = "blk." + std::to_string(layer) + ".";
        writer.tensor(p + "attn_norm.weight", e, 0, 0.05f, 1.0f);
        writer.tensor(p + "attn_q.weight", e, e, 0.15f, 0.0f);
        writer.tensor(p + "attn_k.weight", e, e, 0.15f, 0.0f);
        writer.tensor(p + "attn_v.weight", e, e, 0.15f, 0.0f);
        writer.tensor(p + "attn_output.weight", e, e, 0.15f, 0.0f);
        writer.tensor(p + "attn_q_norm.weight", e, 0, 0.05f, 1.0f);
        writer.tensor(p + "attn_k_norm.weight", e, 0, 0.05f, 1.0f);
        writer.tensor(p + "ffn_norm.weight", e, 0, 0.05f, 1.0f);
        writer.tensor(p + "ffn_gate_inp.weight", e, n, 0.15f, 0.0f);
        writer.tensor3(p + "ffn_gate_exps.weight", e, f, n, 0.15f);
        writer.tensor3(p + "ffn_up_exps.weight", e, f, n, 0.15f);
        writer.tensor3(p + "ffn_down_exps.weight", f, e, n, 0.15f);
    }
    const bool written = gguf_write_to_file(meta, path.c_str(), false);
    gguf_free(meta);
    ggml_free(context);
    if (!written) throw std::runtime_error("tiny moe cannot be written: " + path);
    return path;
}
