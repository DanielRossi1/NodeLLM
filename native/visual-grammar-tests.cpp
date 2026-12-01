#include "visual-grammar.hpp"
#include "grammar-guard.hpp"
#include "reasoning-budget.hpp"
#include <nlohmann/json.hpp>
#include <cmath>
#include <fstream>
#include <iostream>
#include <stdexcept>
#include <limits>
using Json = nlohmann::ordered_json;
static void expect(bool okay, const char *message) { if (!okay) throw std::runtime_error(message); }
static bool allows(llama_sampler *sampler, llama_token token) {
    llama_token_data value{token, 0, 0}; llama_token_data_array array{&value, 1, -1, false};
    try { llama_sampler_apply(sampler, &array); return std::isfinite(value.logit); }
    catch (const std::runtime_error &) { return false; }
}
static std::vector<llama_token> tokens(const llama_vocab *vocab, const std::string &text) {
    const int count = -llama_tokenize(vocab, text.data(), text.size(), nullptr, 0, false, true);
    expect(count > 0, "Empty token fixture"); std::vector<llama_token> out(count);
    expect(llama_tokenize(vocab, text.data(), text.size(), out.data(), out.size(), false, true) == count, "Token count");
    return out;
}
static Json feed(llama_sampler *sampler, const llama_vocab *vocab, llama_token end, const Json &test) {
    bool okay = true; const auto input = tokens(vocab, test.at("text").get<std::string>());
    for (const auto token : input) {
        if (!allows(sampler, token)) { okay = false; break; }
        llama_sampler_accept(sampler, token);
    }
    const bool complete = okay && allows(sampler, end);
    expect(okay == test.at("allowed").get<bool>() && complete == test.at("complete").get<bool>(), "Framing fixture mismatch");
    return {{"id", test.at("id")}, {"allowed", okay}, {"complete", complete}, {"passed", true}};
}
int main(int argc, char **argv) {
    try {
        expect(argc == 3, "Usage: guard-probe model.gguf fixture-directory");
        auto params = llama_model_default_params(); params.vocab_only = true;
        std::unique_ptr<llama_model, decltype(&llama_model_free)> model(llama_model_load_from_file(argv[1], params), llama_model_free);
        expect(model != nullptr, "Model vocabulary unavailable"); const auto *vocab = llama_model_get_vocab(model.get());
        llama_token end = LLAMA_TOKEN_NULL;
        for (int i = 0; i < llama_vocab_n_tokens(vocab); ++i) if (llama_vocab_is_eog(vocab, i)) { end = i; break; }
        expect(end != LLAMA_TOKEN_NULL, "End token unavailable");
        Json report{{"inferenceRun", false}, {"vocabOnly", true}, {"cases", Json::array()}};
        for (int format : {1, 2}) for (bool prefilled : {false, true}) {
            const std::string kind = format == 1 ? "chart" : "diagram";
            const auto name = kind + (prefilled ? "-prefilled" : "-framed");
            std::ifstream file(std::string(argv[2]) + "/" + name + "-cases.json"); Json cases; file >> cases;
            auto grammar = guarded_grammar(make_visual_grammar(vocab, format, prefilled));
            for (const auto &test : cases) {
                llama_sampler_reset(grammar.get()); auto result = feed(grammar.get(), vocab, end, test);
                result["format"] = name; report["cases"].push_back(result);
            }
            llama_sampler_reset(grammar.get());
            // Clone/interleave a partial stream; resetting/cancelling one request cannot change another.
            const auto input = tokens(vocab, cases[0]["text"].get<std::string>());
            const size_t split = input.size() / 2;
            for (size_t i = 0; i < split; ++i) llama_sampler_accept(grammar.get(), input[i]);
            Sampler copy(llama_sampler_clone(grammar.get()), llama_sampler_free);
            llama_sampler_reset(grammar.get());
            for (size_t i = split; i < input.size(); ++i) llama_sampler_accept(copy.get(), input[i]);
            expect(allows(copy.get(), end) && !allows(grammar.get(), end), "Clone/reset isolation");
            // Full actual vocabulary, synthetic logits: mask before top-k can discard every valid token.
            std::vector<llama_token_data> data;
            for (int token = 0; token < llama_vocab_n_tokens(vocab); ++token) data.push_back({token, 0, 0});
            data[end].logit = 100;
            llama_token_data_array array{data.data(), data.size(), -1, false};
            llama_sampler_apply(grammar.get(), &array);
            expect(!std::isfinite(data[end].logit), "Premature EOG must be masked");
            bool finite = false; for (const auto &value : data) finite |= std::isfinite(value.logit);
            expect(finite, "Full vocabulary must retain a candidate");
            llama_token_data bad{end, 100, 0}; llama_token_data_array bad_array{&bad, 1, -1, false};
            bool rejected = false;
            try { llama_sampler_apply(grammar.get(), &bad_array); } catch (const std::runtime_error &) { rejected = true; }
            expect(rejected, "Empty allowed-token set must throw");
            // Exercise the production chain, including adversarial top-k=1 and stochastic filters.
            for (float temperature : {0.0f, 0.7f}) {
                SamplingOptions options; options.visual_format = format; options.prefilled_reasoning = prefilled;
                options.top_k = 1; options.min_p = 0.1f; options.seed = 17; options.repeat_penalty = 1.1f;
                auto chain = make_sampler(vocab, temperature, 0.9f, options);
                for (auto &value : data) value.logit = value.id == end ? 100 : 0;
                array = {data.data(), data.size(), -1, false}; llama_sampler_apply(chain.get(), &array);
                expect(array.selected >= 0 && array.data[array.selected].id != end &&
                    std::isfinite(array.data[array.selected].logit), "Production grammar before top-k");
                llama_sampler_accept(chain.get(), array.data[array.selected].id);
            }
            for (float logit : {std::numeric_limits<float>::quiet_NaN(), INFINITY, -INFINITY}) {
                llama_token_data value{input.front(), logit, 0}; llama_token_data_array item{&value, 1, -1, false};
                rejected = false; try { llama_sampler_apply(grammar.get(), &item); } catch (const std::runtime_error &) { rejected = true; }
                expect(rejected, "Non-finite logits must not silently generate");
            }
            // Forced closure uses the production detector/tokenizer, with remaining budget unchanged.
            if (prefilled) {
                llama_sampler_reset(grammar.get()); ReasoningBudget budget("assistant\n<think>\n", 2);
                for (const auto token : tokens(vocab, "check check")) llama_sampler_accept(grammar.get(), token);
                expect(!budget.observe("check", 5) && budget.observe(" check", 6), "Reasoning budget count");
                for (const auto token : budget.closing_tokens(vocab)) llama_sampler_accept(grammar.get(), token);
                budget.close(); expect(!budget.inside(), "Reasoning budget close");
                const auto artifact = cases[0]["text"].get<std::string>();
                for (const auto token : tokens(vocab, artifact.substr(artifact.find("```")))) llama_sampler_accept(grammar.get(), token);
                expect(allows(grammar.get(), end), "Forced closure then artifact");
            }
        }
        expect([&] { try { make_visual_grammar(vocab, 999, false); return false; } catch (const std::runtime_error &) { return true; } }(), "Unknown format");
        report["cloneResetIsolation"] = true; report["fullVocabularySyntheticMask"] = true;
        report["emptyAndNonFiniteFailClosed"] = true; report["productionForcedReasoningClosure"] = true;
        report["passed"] = true; std::cout << report.dump(2) << '\n'; return 0;
    } catch (const std::exception &error) { std::cerr << error.what() << '\n'; return 1; }
}
