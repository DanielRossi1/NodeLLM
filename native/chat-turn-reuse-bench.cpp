// Host bench (not part of check.sh; needs the llama host build and a GGUF, see tools/streaming-host-tests.sh for the build recipe):
// prefill cost of consecutive turns of one chat under three reuse policies, with the prompts that NativePrompt really encodes
// (gateway/src/test/kotlin/nodellm/android/TurnTailDump.kt writes them) rendered by the model's own chat template.
//
//   partial-kv    attention-only memory: the cached tokens are truncated to the longest common prefix (native/prompt-cache.hpp).
//   exact-before  recurrent or hybrid memory as it was: only the system-prefix snapshot and the step checkpoint (taken after the
//                 tail of the latest request) can be restored; nothing is ever truncated.
//   exact-after   the same plus the turn checkpoint (taken where the next turn stops sharing tokens, native/step-checkpoint.hpp).
//
// The two exact modes run the policy on whatever model is given: a transformer exercises the same checkpoint logic with real
// state copies and real timings, but its numbers are not those of a hybrid model. Usage: chat-turn-reuse-bench <model.gguf> <dump> [repeats]
#include "llama.h"
#include "prefix-boundary.hpp"
#include "prefix-snapshot-llama.hpp"
#include "prefix-snapshot.hpp"
#include "prompt-template.hpp"
#include "step-checkpoint.hpp"
#include <algorithm>
#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <fstream>
#include <memory>
#include <sstream>
#include <string>
#include <vector>

// The pinned Jinja interpreter reports fatal ggml errors through this hook (see template-tests-main.cpp).
extern "C" void ggml_abort(const char *, int, const char *, ...) { std::abort(); }

namespace {
using Clock = std::chrono::steady_clock;
using Tokens = std::vector<int32_t>;
constexpr size_t kChunk = 256;

void expect(bool condition, const std::string &what) {
    if (!condition) { std::fprintf(stderr, "FAILED: %s\n", what.c_str()); std::exit(1); }
}
double ms_since(Clock::time_point start) { return std::chrono::duration<double, std::milli>(Clock::now() - start).count(); }

struct Turn {
    bool thinking = true;
    int settled_index = -1;
    std::string tools, settled;
    std::vector<std::string> roles, contents;
};

std::vector<Turn> read_dump(const std::string &path) {
    std::ifstream in(path, std::ios::binary);
    expect(in.good(), "dump is readable: " + path);
    std::vector<Turn> turns;
    std::string line;
    auto payload = [&](size_t size) { std::string text(size, '\0'); in.read(text.data(), static_cast<std::streamsize>(size)); in.get(); return text; };
    while (std::getline(in, line)) {
        std::istringstream header(line);
        std::string label;
        header >> label;
        if (label == "TURN") { turns.emplace_back(); int thinking; header >> thinking >> turns.back().settled_index; turns.back().thinking = thinking != 0; continue; }
        size_t size = 0;
        if (label == "MSG") { std::string role; header >> role >> size; turns.back().roles.push_back(role); turns.back().contents.push_back(payload(size)); }
        else if (label == "TOOLS") { header >> size; turns.back().tools = payload(size); }
        else if (label == "SETTLED") { header >> size; turns.back().settled = payload(size); }
    }
    return turns;
}

struct Bench {
    llama_model *model;
    const llama_vocab *vocab;
    std::unique_ptr<PromptTemplate> templ;
    int32_t n_threads = 8;

    Tokens render(const Turn &turn, const std::vector<std::string> &roles, const std::vector<std::string> &contents) const {
        const std::string text = templ->render(roles, contents, turn.tools, turn.thinking);
        std::vector<llama_token> out(text.size() + 16);
        const int32_t count = llama_tokenize(vocab, text.c_str(), static_cast<int32_t>(text.size()), out.data(), static_cast<int32_t>(out.size()), false, true);
        expect(count > 0, "tokenize");
        return Tokens(out.begin(), out.begin() + count);
    }
    Tokens prompt(const Turn &turn) const { return render(turn, turn.roles, turn.contents); }

    // The boundary where the prompt stops sharing tokens with the prompt of a continuation (a probe).
    size_t step_boundary(const Turn &turn, const Tokens &tokens, size_t reused) const {
        std::vector<Tokens> probes;
        for (const auto &shape : std::vector<std::pair<std::vector<std::string>, std::vector<std::string>>>{{{"assistant", "tool"}, {"x", "x"}}, {{"assistant"}, {"x"}}}) {
            auto roles = turn.roles, contents = turn.contents;
            roles.insert(roles.end(), shape.first.begin(), shape.first.end());
            contents.insert(contents.end(), shape.second.begin(), shape.second.end());
            try { probes.push_back(render(turn, roles, contents)); } catch (...) {}
        }
        return choose_turn_boundary(tokens, probes, reused, kMinimumPrefixTokens);
    }
    size_t turn_boundary(const Turn &turn, const Tokens &tokens, size_t reused) const {
        if (turn.settled_index < 0 || turn.settled.empty()) return 0;
        const auto index = static_cast<size_t>(turn.settled_index);
        std::vector<std::string> roles(turn.roles.begin(), turn.roles.begin() + static_cast<std::ptrdiff_t>(index) + 1);
        std::vector<std::string> contents(turn.contents.begin(), turn.contents.begin() + static_cast<std::ptrdiff_t>(index) + 1);
        contents.back() = turn.settled;
        roles.push_back("assistant"); contents.push_back("x");
        const size_t at = stable_turn_boundary(tokens, render(turn, roles, contents));
        return at > reused && at >= kMinimumPrefixTokens && at <= tokens.size() ? at : 0;
    }
    size_t system_prefix(const Turn &turn, const Tokens &tokens) const {
        const prefix_boundary::Render<int32_t> rendering = [&](const std::vector<std::string> &roles, const std::vector<std::string> &contents) { return render(turn, roles, contents); };
        return prefix_boundary::system_prefix_length<int32_t>(rendering, turn.contents[0], tokens, kMinimumPrefixTokens);
    }
};

struct TurnResult { size_t prompt = 0, reused = 0, prefilled = 0; double ms = 0; const char *source = "none"; };

using ContextPtr = std::unique_ptr<llama_context, decltype(&llama_free)>;
ContextPtr make_context(llama_model *model, int32_t threads) {
    auto params = llama_context_default_params();
    params.n_ctx = 8192; params.n_batch = kChunk; params.n_ubatch = kChunk; params.n_threads = threads; params.n_threads_batch = threads;
    auto context = ContextPtr(llama_init_from_model(model, params), llama_free);
    expect(context != nullptr, "context initializes");
    return context;
}

void prefill(llama_context *context, const Tokens &tokens, size_t from, size_t to) {
    for (size_t offset = from; offset < to; offset += kChunk) {
        const size_t count = std::min(kChunk, to - offset);
        expect(llama_decode(context, llama_batch_get_one(const_cast<llama_token *>(tokens.data() + offset), static_cast<int32_t>(count))) == 0, "decode");
    }
}

std::vector<TurnResult> run(const Bench &bench, const std::vector<Turn> &turns, const std::string &mode) {
    auto context = make_context(bench.model, bench.n_threads);
    const std::string key = "owner|bench";
    StepCheckpoint prefix, step, turn_slot;
    Tokens cached; // partial-kv: what the memory holds, in position order
    std::vector<TurnResult> results;
    for (const auto &turn : turns) {
        const Tokens tokens = bench.prompt(turn);
        TurnResult result; result.prompt = tokens.size();
        if (prefix.empty()) { // the system prefix is warm in every mode (warm-up of the node), built before the timed turns
            const size_t system = bench.system_prefix(turn, tokens);
            llama_memory_clear(llama_get_memory(context.get()), true);
            prefill(context.get(), tokens, 0, system);
            prefix = StepCheckpoint{key, Tokens(tokens.begin(), tokens.begin() + static_cast<std::ptrdiff_t>(system)), capture_sequence(context.get())};
        }
        const auto start = Clock::now();
        size_t reused = 0;
        if (mode == "partial-kv") {
            const size_t limit = std::min(cached.size(), tokens.size() - 1);
            reused = static_cast<size_t>(std::mismatch(cached.begin(), cached.begin() + static_cast<std::ptrdiff_t>(limit), tokens.begin()).first - cached.begin());
            const size_t from_snapshot = checkpoint_reuse(prefix, key, tokens);
            if (from_snapshot > reused) { expect(restore_sequence(context.get(), prefix.state), "prefix restores"); reused = from_snapshot; result.source = "prefix"; }
            else if (reused > 0) { expect(llama_memory_seq_rm(llama_get_memory(context.get()), 0, static_cast<llama_pos>(reused), -1), "truncate"); result.source = "lcp"; }
            else llama_memory_clear(llama_get_memory(context.get()), true);
            prefill(context.get(), tokens, reused, tokens.size());
            cached = tokens;
        } else {
            const bool with_turn = mode == "exact-after";
            const auto choice = choose_checkpoint(step, with_turn ? turn_slot : StepCheckpoint{}, key, tokens);
            const size_t from_snapshot = checkpoint_reuse(prefix, key, tokens);
            if (choice.reuse >= from_snapshot && choice.reuse > 0) {
                const auto &slot = choice.slot == CheckpointSlot::Step ? step : turn_slot;
                expect(restore_sequence(context.get(), slot.state), "checkpoint restores");
                reused = choice.reuse; result.source = choice.slot == CheckpointSlot::Step ? "step" : "turn";
            } else if (from_snapshot > 0) {
                expect(restore_sequence(context.get(), prefix.state), "prefix restores");
                reused = from_snapshot; result.source = "prefix";
            } else llama_memory_clear(llama_get_memory(context.get()), true);
            const size_t step_at = bench.step_boundary(turn, tokens, reused);
            const size_t turn_at = with_turn ? bench.turn_boundary(turn, tokens, reused) : 0;
            const auto stops = plan_checkpoint_stops(turn_at, step_at, reused, tokens.size(), 0, false);
            size_t position = reused;
            auto keep = [&](size_t stop, StepCheckpoint &slot) {
                prefill(context.get(), tokens, position, stop); position = stop;
                slot = StepCheckpoint{key, Tokens(tokens.begin(), tokens.begin() + static_cast<std::ptrdiff_t>(stop)), capture_sequence(context.get())};
            };
            if (stops.turn) keep(stops.turn, turn_slot);
            if (stops.step) keep(stops.step, step);
            prefill(context.get(), tokens, position, tokens.size());
        }
        result.ms = ms_since(start); result.reused = reused; result.prefilled = tokens.size() - reused;
        results.push_back(result);
    }
    return results;
}
} // namespace

int main(int argc, char **argv) {
    expect(argc > 2, "usage: chat-turn-reuse-bench <model.gguf> <dump> [repeats]");
    const int repeats = argc > 3 ? std::atoi(argv[3]) : 3;
    llama_backend_init();
    auto model_params = llama_model_default_params();
    model_params.n_gpu_layers = 0;
    std::unique_ptr<llama_model, decltype(&llama_model_free)> model(llama_model_load_from_file(argv[1], model_params), llama_model_free);
    expect(model != nullptr, "model loads");
    const auto *vocab = llama_model_get_vocab(model.get());
    const char *source = llama_model_chat_template(model.get(), nullptr);
    expect(source != nullptr, "model has a chat template");
    auto piece = [&](llama_token token) { return token == LLAMA_TOKEN_NULL ? std::string() : std::string(llama_vocab_get_text(vocab, token)); };
    Bench bench{model.get(), vocab, std::make_unique<PromptTemplate>(source, piece(llama_vocab_bos(vocab)), piece(llama_vocab_eos(vocab)),
                                                                    llama_vocab_get_add_bos(vocab), llama_vocab_get_add_eos(vocab))};
    const auto turns = read_dump(argv[2]);
    expect(!turns.empty(), "the dump holds turns");
    std::printf("model=%s turns=%zu repeats=%d threads=%d\n", argv[1], turns.size(), repeats, bench.n_threads);
    std::printf("%-13s %4s %7s %7s %9s %9s %-7s\n", "policy", "turn", "prompt", "reused", "prefilled", "ms(med)", "source");
    std::vector<std::vector<TurnResult>> first_runs; // one run per policy, for the assertions below
    for (const std::string mode : {"partial-kv", "exact-before", "exact-after"}) {
        std::vector<std::vector<TurnResult>> runs;
        for (int rep = 0; rep < repeats; ++rep) runs.push_back(run(bench, turns, mode));
        size_t prefilled = 0; double total = 0;
        for (size_t index = 0; index < turns.size(); ++index) {
            std::vector<double> times;
            for (const auto &one : runs) times.push_back(one[index].ms);
            std::sort(times.begin(), times.end());
            const auto &first = runs.front()[index];
            std::printf("%-13s %4zu %7zu %7zu %9zu %9.0f %-7s\n", mode.c_str(), index + 1, first.prompt, first.reused, first.prefilled, times[times.size() / 2], first.source);
            prefilled += first.prefilled; total += times[times.size() / 2];
        }
        std::printf("%-13s total prefilled=%zu tokens, %.0f ms\n", mode.c_str(), prefilled, total);
        first_runs.push_back(runs.front());
    }
    // Contract: with the turn checkpoint an exact-state chat reuses exactly what truncation reuses (the longest common prefix of
    // consecutive turns), and never less than before it. Tokens of the previous request's tail and the answer are always decoded again.
    for (size_t index = 1; index < turns.size(); ++index) {
        const auto &lcp = first_runs[0][index], &before = first_runs[1][index], &after = first_runs[2][index];
        expect(after.reused == lcp.reused, "turn " + std::to_string(index + 1) + ": the turn checkpoint reuses the longest common prefix");
        expect(after.reused >= before.reused, "turn " + std::to_string(index + 1) + ": the turn checkpoint never reuses less");
        expect(lcp.reused > first_runs[0][index - 1].reused, "turn " + std::to_string(index + 1) + ": the shared head grows with the chat");
    }
    return 0;
}
