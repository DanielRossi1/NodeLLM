#pragma once
// Helpers of the drafter bench tools (draft-bench-llama.cpp, draft-sim.cpp): files, timing, a model session.
#include "decode-meter.hpp"
#include "mtp-draft.hpp"
#include <algorithm>
#include <chrono>
#include <cstdint>
#include <dirent.h>
#include <fstream>
#include <memory>
#include <sstream>
#include <string>
#include <vector>

namespace draft_bench {
using Tokens = std::vector<llama_token>;

inline double now_ms() {
    return std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now().time_since_epoch()).count();
}
inline double median(std::vector<double> v) { std::sort(v.begin(), v.end()); return v.empty() ? 0 : v[v.size() / 2]; }
inline std::string read_file(const std::string &path) { std::ifstream in(path); std::stringstream b; b << in.rdbuf(); return b.str(); }

inline std::vector<std::string> prompt_names_ext(const std::string &dir, const std::string &ext) {
    std::vector<std::string> names;
    if (DIR *d = opendir(dir.c_str())) {
        while (const dirent *e = readdir(d)) {
            const std::string f = e->d_name;
            if (f.size() > ext.size() && f.substr(f.size() - ext.size()) == ext) names.push_back(f.substr(0, f.size() - ext.size()));
        }
        closedir(d);
    }
    std::sort(names.begin(), names.end());
    return names;
}

inline std::vector<std::string> prompt_names(const std::string &dir) { return prompt_names_ext(dir, ".txt"); }

inline Tokens tokenize(const llama_model *model, const std::string &text) {
    Tokens t(text.size() + 8);
    t.resize(static_cast<size_t>(llama_tokenize(llama_model_get_vocab(model), text.c_str(), static_cast<int32_t>(text.size()),
                                                t.data(), static_cast<int32_t>(t.size()), true, true)));
    return t;
}

// Token file: "<prompt length>\n" then ids separated by spaces.
inline void write_tokens(const std::string &path, size_t prompt_len, const Tokens &all) {
    std::ofstream out(path);
    out << prompt_len << "\n";
    for (auto t : all) out << t << " ";
}
inline bool read_tokens(const std::string &path, size_t &prompt_len, Tokens &all) {
    std::ifstream in(path);
    if (!(in >> prompt_len)) return false;
    llama_token t;
    while (in >> t) all.push_back(t);
    return true;
}

struct Session {
    llama_context_params params;
    std::unique_ptr<llama_context, decltype(&llama_free)> ctx;
    std::unique_ptr<MtpDraft> mtp;
    std::unique_ptr<llama_sampler, decltype(&llama_sampler_free)> sampler{llama_sampler_init_greedy(), llama_sampler_free};
    const llama_vocab *vocab;
    Session(llama_model *model, llama_context_params p, bool with_mtp)
        : params(p), ctx(llama_init_from_model(model, p), llama_free), vocab(llama_model_get_vocab(model)) {
        if (with_mtp) mtp = MtpDraft::create(ctx.get(), p);
    }
    void prefill(const Tokens &prompt) {
        for (size_t at = 0; at < prompt.size(); at += 512)
            decode_metered(ctx.get(), nullptr, llama_batch_get_one(const_cast<llama_token *>(prompt.data() + at),
                           static_cast<int32_t>(std::min<size_t>(512, prompt.size() - at))));
    }
    void decode(llama_token *t, int n) { decode_metered(ctx.get(), nullptr, llama_batch_get_one(t, n)); }
    void decode_logits(llama_token *t, int n) {  // logits for every row, as a verification batch
        const llama_pos start = llama_memory_seq_pos_max(llama_get_memory(ctx.get()), 0) + 1;
        llama_batch b = llama_batch_init(n, 0, 1);
        for (int i = 0; i < n; ++i) { b.token[i] = t[i]; b.pos[i] = start + i; b.n_seq_id[i] = 1; b.seq_id[i][0] = 0; b.logits[i] = 1; }
        b.n_tokens = n;
        decode_metered(ctx.get(), nullptr, b);
        llama_batch_free(b);
    }
};
// Real chat logs (private, kept outside the repository): NAME.txt with generated spans between \x01 and \x02.
// Writes NAME.tok (ids) and NAME.mask (1 = generated token); only derived token ids leave this step.
inline void tokenize_logs(llama_model *model, const std::string &dir, const std::string &out) {
    for (const auto &name : prompt_names_ext(dir, ".txt")) {
        const std::string text = read_file(dir + "/" + name + ".txt");
        Tokens all; std::string mask;
        size_t at = 0;
        while (at < text.size()) {
            const bool gen = text[at] == '\x01';
            if (gen) ++at;
            size_t end = text.find(gen ? '\x02' : '\x01', at);
            if (end == std::string::npos) end = text.size();
            for (auto t : tokenize(model, text.substr(at, end - at))) { all.push_back(t); mask += gen ? '1' : '0'; }
            at = end + (gen ? 1 : 0);
        }
        write_tokens(out + "/" + name + ".tok", 0, all);
        std::ofstream(out + "/" + name + ".mask") << mask;
    }
}

}  // namespace draft_bench
