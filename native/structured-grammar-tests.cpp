// Vocabulary-only check of the client JSON grammars. Each fixture holds a GBNF body from the gateway converter,
// valid and invalid texts. Accepted texts must pass every token and then allow end-of-generation; rejected texts must
// fail. No model weights are loaded and no inference runs.
#include "structured-grammar.hpp"
#include <nlohmann/json.hpp>
#include <algorithm>
#include <cmath>
#include <filesystem>
#include <fstream>
#include <iostream>
#include <stdexcept>
using Json = nlohmann::ordered_json;

static void expect(bool okay, const std::string &message) { if (!okay) throw std::runtime_error(message); }

static std::vector<llama_token> tokens(const llama_vocab *vocab, const std::string &text) {
    const int count = -llama_tokenize(vocab, text.data(), text.size(), nullptr, 0, false, true);
    expect(count > 0, "Empty token fixture");
    std::vector<llama_token> out(count);
    expect(llama_tokenize(vocab, text.data(), text.size(), out.data(), out.size(), false, true) == count, "Token count");
    return out;
}

static bool allows(llama_sampler *sampler, llama_token token) {
    llama_token_data value{token, 0, 0};
    llama_token_data_array array{&value, 1, -1, false};
    llama_sampler_apply(sampler, &array);
    return std::isfinite(value.logit);
}

// True when every token is allowed in turn and end-of-generation is allowed after the text.
static bool accepts(const llama_vocab *vocab, const std::string &body, bool prefilled, const std::string &text, llama_token end) {
    auto sampler = make_structured_grammar(vocab, body, prefilled);
    for (const auto token : tokens(vocab, text)) {
        if (!allows(sampler.get(), token)) return false;
        llama_sampler_accept(sampler.get(), token);
    }
    return allows(sampler.get(), end);
}

// Production chain (grammar first, then top-k 1 and the stochastic filters): with end-of-generation boosted, the
// selected token must still be a grammar-valid one.
static bool chain_masks_end(const llama_vocab *vocab, const std::string &body, llama_token end) {
    SamplingOptions options;
    options.structured_grammar = body; options.top_k = 1; options.seed = 17; options.repeat_penalty = 1.1f;
    auto chain = make_sampler(vocab, 0.7f, 0.9f, options);
    std::vector<llama_token_data> data;
    for (int token = 0; token < llama_vocab_n_tokens(vocab); ++token) data.push_back({token, 0, 0});
    data[end].logit = 100;
    llama_token_data_array array{data.data(), data.size(), -1, false};
    llama_sampler_apply(chain.get(), &array);
    return array.selected >= 0 && data[array.selected].id != end && std::isfinite(data[array.selected].logit);
}

// Grammar after sampling (greedy chain): a grammar-valid best candidate is kept; a rejected best candidate is replaced by the
// best valid one; a grammar with no valid candidate fails closed instead of returning a masked token.
static std::vector<llama_token_data> logits_for(const llama_vocab *vocab, float fill) {
    std::vector<llama_token_data> data;
    for (int token = 0; token < llama_vocab_n_tokens(vocab); ++token) data.push_back({token, fill, 0});
    return data;
}

static void grammar_after_checks(const llama_vocab *vocab, const std::string &body, llama_token first, llama_token end) {
    SamplingOptions options;
    options.structured_grammar = body;
    auto greedy = [&] { return make_sampler(vocab, 0.0f, 1.0f, options); };
    auto kept = logits_for(vocab, 0);
    kept[first].logit = 10;
    llama_token_data_array keptArray{kept.data(), kept.size(), -1, false};
    auto sampler = greedy();
    llama_sampler_apply(sampler.get(), &keptArray);
    expect(keptArray.selected >= 0 && kept[keptArray.selected].id == first, "Grammar-valid best candidate must be kept");
    auto rejected = logits_for(vocab, 0);
    rejected[first].logit = 5;
    rejected[end].logit = 10;
    llama_token_data_array rejectedArray{rejected.data(), rejected.size(), -1, false};
    sampler = greedy();
    llama_sampler_apply(sampler.get(), &rejectedArray);
    expect(rejectedArray.selected >= 0 && rejected[rejectedArray.selected].id == first, "Rejected best candidate must yield the best valid one");
    auto none = logits_for(vocab, -INFINITY);
    none[end].logit = 0;
    llama_token_data_array noneArray{none.data(), none.size(), -1, false};
    sampler = greedy();
    bool failed = false;
    try { llama_sampler_apply(sampler.get(), &noneArray); } catch (const std::runtime_error &) { failed = true; }
    expect(failed, "A grammar without a valid candidate must fail closed");
}

int main(int argc, char **argv) {
    try {
        expect(argc == 3, "Usage: structured-grammar-tests model.gguf fixture-directory");
        auto params = llama_model_default_params();
        params.vocab_only = true;
        std::unique_ptr<llama_model, decltype(&llama_model_free)> model(llama_model_load_from_file(argv[1], params), llama_model_free);
        expect(model != nullptr, "Model vocabulary unavailable");
        const auto *vocab = llama_model_get_vocab(model.get());
        llama_token end = LLAMA_TOKEN_NULL;
        for (int i = 0; i < llama_vocab_n_tokens(vocab); ++i) if (llama_vocab_is_eog(vocab, i)) { end = i; break; }
        expect(end != LLAMA_TOKEN_NULL, "End token unavailable");

        Json report{{"inferenceRun", false}, {"vocabOnly", true}, {"cases", Json::array()}};
        std::vector<std::filesystem::path> files;
        for (const auto &entry : std::filesystem::directory_iterator(argv[2])) if (entry.path().extension() == ".json") files.push_back(entry.path());
        std::sort(files.begin(), files.end());
        expect(!files.empty(), "No structured grammar fixtures");
        for (const auto &file : files) {
            std::ifstream stream(file);
            const Json fixture = Json::parse(stream);
            const auto name = fixture.at("name").get<std::string>();
            const auto body = fixture.at("body").get<std::string>();
            size_t valid = 0, invalid = 0, prefilled = 0;
            for (const auto &text : fixture.at("valid")) {
                const auto value = text.get<std::string>();
                expect(accepts(vocab, body, false, value, end), name + ": valid text rejected: " + value);
                ++valid;
                if (value.rfind("<think>", 0) == 0) {
                    // Prompt already opened <think>: the same reasoning-prefixed text starts after the tag.
                    expect(accepts(vocab, body, true, value.substr(7), end), name + ": prefilled reasoning rejected");
                    ++prefilled;
                }
            }
            for (const auto &text : fixture.at("invalid")) {
                const auto value = text.get<std::string>();
                expect(!accepts(vocab, body, false, value, end), name + ": invalid text accepted: " + value);
                ++invalid;
            }
            expect(chain_masks_end(vocab, body, end), name + ": production chain selected end-of-generation before the answer");
            if (valid > 0) grammar_after_checks(vocab, body, tokens(vocab, fixture.at("valid").at(0).get<std::string>()).front(), end);
            report["cases"].push_back({{"name", name}, {"valid", valid}, {"invalid", invalid}, {"prefilledReasoning", prefilled}, {"passed", true}});
        }
        expect([&] { try { make_structured_grammar(vocab, "answer ::= [", false); return false; }
            catch (const std::runtime_error &) { return true; } }(), "Malformed grammar must be rejected");
        expect([&] { try { structured_grammar_text("root ::= \"x\"\n", false); return false; }
            catch (const std::runtime_error &) { return true; } }(), "Grammar without answer must be rejected");
        expect([&] { try { SamplingOptions both; both.visual_format = 1; both.structured_grammar = "answer ::= \"x\"\n";
                make_sampler(vocab, 0.7f, 0.9f, both); return false; } catch (const std::runtime_error &) { return true; } }(),
               "Visual and structured grammars must not combine");
        report["malformedRejected"] = true; report["productionChainMasksEnd"] = true; report["passed"] = true;
        std::cout << report.dump(2) << '\n';
        return 0;
    } catch (const std::exception &error) {
        std::cerr << error.what() << '\n';
        return 1;
    }
}
