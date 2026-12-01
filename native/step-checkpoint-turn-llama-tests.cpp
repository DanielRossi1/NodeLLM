// Host test with a real GGUF tokenizer (argv[1]) and the rendered turn shapes of the repository template (argv[2],
// native/step-checkpoint-fixtures/qwen3-turns.txt): for thinking off and on, after a plain user turn and after a tool result,
// the boundary of step 1 must be a prefix that step 2 shares, and step 2 must reuse exactly that checkpoint.
#include "llama.h"
#include "prefix-snapshot.hpp"
#include "step-checkpoint.hpp"
#include <cstdio>
#include <cstdlib>
#include <fstream>
#include <map>
#include <sstream>
#include <string>
#include <vector>

namespace {
void expect(bool condition, const std::string &what) {
    if (!condition) { std::fprintf(stderr, "FAILED: %s\n", what.c_str()); std::exit(1); }
}

// Sections "== <case> thinking=on|off" then "== step1|probe|toolprobe|step2"; the text of a section ends before the next header.
std::map<std::string, std::string> read_sections(const std::string &path) {
    std::ifstream in(path);
    expect(in.good(), "fixture is readable: " + path);
    std::map<std::string, std::string> sections;
    std::string key, text, line, name;
    auto flush = [&]() { if (!key.empty()) sections[key] = text; text.clear(); };
    while (std::getline(in, line)) {
        if (line.rfind("== ", 0) != 0) { text += line + "\n"; continue; }
        flush();
        if (line.find("thinking=") != std::string::npos) {
            name = line.substr(3, line.find(' ', 3) - 3);
            key = name + ":meta";
        } else {
            key = name + ":" + line.substr(3);
        }
    }
    flush();
    return sections;
}

std::string body(const std::string &section) {
    return !section.empty() && section.back() == '\n' ? section.substr(0, section.size() - 1) : section;
}

std::vector<int32_t> tokenize(const llama_vocab *vocab, const std::string &text) {
    std::vector<llama_token> out(text.size() + 16);
    const int32_t count = llama_tokenize(vocab, text.c_str(), static_cast<int32_t>(text.size()), out.data(),
                                         static_cast<int32_t>(out.size()), false, true);
    expect(count > 0, "tokenize fixture text");
    out.resize(static_cast<size_t>(count));
    return out;
}
} // namespace

int main(int argc, char **argv) {
    expect(argc > 2, "usage: step-checkpoint-turn-llama <model.gguf> <turn-fixture.txt>");
    llama_backend_init();
    auto params = llama_model_default_params();
    params.vocab_only = true;
    llama_model *model = llama_model_load_from_file(argv[1], params);
    expect(model != nullptr, "model vocabulary loads");
    const llama_vocab *vocab = llama_model_get_vocab(model);
    const auto sections = read_sections(argv[2]);

    for (const char *name : {"short-off", "standard-on", "tool-off", "tool-on"}) {
        const std::string label = name;
        const auto step1 = tokenize(vocab, body(sections.at(label + ":step1")));
        const auto assistant = tokenize(vocab, body(sections.at(label + ":probe")));
        const auto tool = tokenize(vocab, body(sections.at(label + ":toolprobe")));
        const auto step2 = tokenize(vocab, body(sections.at(label + ":step2")));

        const size_t boundary = choose_turn_boundary(step1, {tool, assistant}, 0, kMinimumPrefixTokens);
        size_t shared = 0; // what a real step 2 shares with step 1: the largest prefix both can reuse
        while (shared < step1.size() && shared < step2.size() && step1[shared] == step2[shared]) ++shared;

        std::printf("%-12s step1=%zu step2=%zu assistant-probe=%zu tool-probe=%zu boundary=%zu shared-with-step2=%zu\n", name,
                    step1.size(), step2.size(), stable_turn_boundary(step1, assistant), stable_turn_boundary(step1, tool), boundary, shared);
        expect(boundary > 0, label + ": a boundary is found");
        expect(boundary == shared, label + ": step 2 reuses exactly the boundary of step 1");
        const StepCheckpoint checkpoint{"owner|turn", std::vector<int32_t>(step1.begin(), step1.begin() + static_cast<std::ptrdiff_t>(boundary)),
                                        std::vector<uint8_t>(1, 1)};
        expect(checkpoint_reuse(checkpoint, "owner|turn", step2) == boundary, label + ": checkpoint reused by step 2");
    }
    llama_model_free(model);
    llama_backend_free();
    std::puts("step-checkpoint-turn: 4 turn shapes passed");
    return 0;
}
