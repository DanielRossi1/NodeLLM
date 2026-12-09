// Host test with a real GGUF (argv[1]): grammar-constrained greedy decoding with character-prefix grammar drafts
// (speculative-draft.hpp) must emit exactly the tokens of plain grammar-constrained greedy decoding, on four JSON schemas.
// Prints tokens per pass for each schema (passes = verify batches + single-token decodes).
#include "grammar-after-sampling.hpp"
#include "speculative-decoder.hpp"
#include <cstdio>
#include <cstdlib>
#include <memory>
#include <string>
#include <vector>

namespace {
using Tokens = std::vector<llama_token>;
constexpr int kGenerate = 96;

void expect(bool condition, const char *what) {
    if (!condition) { std::fprintf(stderr, "FAILED: %s\n", what); std::exit(1); }
}

struct Schema { const char *name; const char *body; const char *prompt; };
const Schema kSchemas[] = {
    {"flat", R"(answer ::= "{" ws "\"name\"" ws ":" ws str ws "," ws "\"city\"" ws ":" ws str ws "," ws "\"age\"" ws ":" ws num ws "}"
str ::= "\"" [a-zA-Z ]* "\""
num ::= [0-9]+
)", "Describe a person named Mario from Rome, age 30, as JSON."},
    {"nested", R"(answer ::= "{" ws "\"person\"" ws ":" ws "{" ws "\"name\"" ws ":" ws str ws "," ws "\"address\"" ws ":" ws "{" ws "\"city\"" ws ":" ws str ws "}" ws "}" ws "}"
str ::= "\"" [a-zA-Z ]* "\""
)", "Describe a person named Mario living in Rome as nested JSON with person, name and address.city."},
    {"array", R"(answer ::= "[" ws item (ws "," ws item)* ws "]"
item ::= "{" ws "\"id\"" ws ":" ws num ws "," ws "\"label\"" ws ":" ws str ws "}"
str ::= "\"" [a-zA-Z ]* "\""
num ::= [0-9]+
)", "List three items as a JSON array of objects with id and label."},
    {"enum", R"(answer ::= "{" ws "\"status\"" ws ":" ws status ws "," ws "\"priority\"" ws ":" ws prio ws "," ws "\"color\"" ws ":" ws color ws "," ws "\"done\"" ws ":" ws bool ws "}"
status ::= "\"open\"" | "\"closed\"" | "\"pending\""
prio ::= "\"low\"" | "\"medium\"" | "\"high\""
color ::= "\"red\"" | "\"green\"" | "\"blue\""
bool ::= "true" | "false"
)", "Describe a task as JSON with status, priority, color and done."},
};

struct Run { Tokens out; int passes = 0, drafted = 0, accepted = 0; };

Sampler grammar_greedy(const llama_vocab *vocab, const char *body) {
    const std::string grammar = std::string("root ::= ws answer ws\nws ::= [ \\t\\n\\r]{0,16}\n") + body;
    Sampler grammar_sampler(llama_sampler_init_grammar(vocab, grammar.c_str(), "root"), llama_sampler_free);
    expect(grammar_sampler != nullptr, "grammar accepted by the runtime");
    Sampler chain(llama_sampler_chain_init(llama_sampler_chain_default_params()), llama_sampler_free);
    llama_sampler_chain_add(chain.get(), llama_sampler_init_greedy());
    return grammar_after_sampling(std::move(chain), std::move(grammar_sampler));
}

Run generate(llama_model *model, const Tokens &prompt, const Schema &schema, bool speculative) {
    auto params = llama_context_default_params();
    params.n_ctx = 2048; params.n_batch = params.n_ubatch = 512;
    params.n_rs_seq = 3;  // per-token recurrent snapshots, as in the decoder's host test
    std::unique_ptr<llama_context, decltype(&llama_free)> ctx(llama_init_from_model(model, params), llama_free);
    expect(ctx != nullptr, "context");
    const llama_vocab *vocab = llama_model_get_vocab(model);
    Sampler sampler = grammar_greedy(vocab, schema.body);
    expect(llama_decode(ctx.get(), llama_batch_get_one(const_cast<llama_token *>(prompt.data()), static_cast<int32_t>(prompt.size()))) == 0, "prefill");
    Tokens fed = prompt;
    NgramDraftConfig config;
    SpeculativeDecoder spec(ctx.get(), nullptr, fed, config);
    Run run;
    int plain_decodes = 0;
    for (int i = 0; i < kGenerate; ++i) {
        SpeculativeToken next = speculative ? spec.next(sampler.get(), vocab, true, kGenerate - i)
                                            : SpeculativeToken{llama_sampler_sample(sampler.get(), ctx.get(), -1), false};
        run.out.push_back(next.token);
        if (llama_vocab_is_eog(vocab, next.token)) break;
        if (next.fed) continue;
        ++plain_decodes;
        if (speculative) spec.decode_plain(next.token);
        else {
            expect(llama_decode(ctx.get(), llama_batch_get_one(&next.token, 1)) == 0, "decode");
            fed.push_back(next.token);
        }
    }
    run.passes = plain_decodes + (speculative ? spec.stats().batches : 0);
    run.drafted = spec.drafted();
    run.accepted = spec.accepted();
    return run;
}
}  // namespace

int main(int argc, char **argv) {
    expect(argc >= 2, "usage: grammar-draft-llama model.gguf");
    llama_backend_init();
    std::unique_ptr<llama_model, decltype(&llama_model_free)> model(llama_model_load_from_file(argv[1], llama_model_default_params()), llama_model_free);
    expect(model != nullptr, "model load");
    int total_drafted = 0;
    for (const auto &schema : kSchemas) {
        const std::string text = std::string("<|im_start|>user\n") + schema.prompt + "<|im_end|>\n<|im_start|>assistant\n<think>\n\n</think>\n\n";
        Tokens prompt(text.size() + 8);
        prompt.resize(static_cast<size_t>(llama_tokenize(llama_model_get_vocab(model.get()), text.c_str(), static_cast<int32_t>(text.size()),
                                                         prompt.data(), static_cast<int32_t>(prompt.size()), false, true)));
        const Run plain = generate(model.get(), prompt, schema, false);
        const Run spec = generate(model.get(), prompt, schema, true);
        const bool identical = plain.out == spec.out;
        std::printf("%s: tokens %zu, plain passes %d (1.00 tok/pass), grammar-draft passes %d (%.2f tok/pass), drafted %d accepted %d, identical=%d\n",
                    schema.name, spec.out.size(), plain.passes, spec.passes, static_cast<double>(spec.out.size()) / spec.passes,
                    spec.drafted, spec.accepted, identical ? 1 : 0);
        expect(identical, "grammar-draft greedy tokens identical to plain grammar-constrained greedy");
        total_drafted += spec.drafted;
    }
    expect(total_drafted > 0, "grammar drafts were proposed on at least one schema");
    return 0;
}
