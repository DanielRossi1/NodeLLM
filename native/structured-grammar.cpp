#include "structured-grammar.hpp"
#include "thought-grammar.hpp"
#include <stdexcept>

std::string structured_grammar_text(const std::string &body, bool prefilled) {
    if (body.empty() || body.find("answer ::=") == std::string::npos) throw std::runtime_error("Invalid structured output grammar");
    const std::string root = prefilled ? "root ::= thought ws\n" : "root ::= ws (answer | \"<think>\" thought) ws\n";
    return root + thought_grammar("answer") + body;
}

Sampler make_structured_grammar(const llama_vocab *vocab, const std::string &body, bool prefilled) {
    const auto grammar = structured_grammar_text(body, prefilled);
    Sampler sampler(llama_sampler_init_grammar(vocab, grammar.c_str(), "root"), llama_sampler_free);
    // llama.cpp prints the parser position on stderr; the caller gets one clear failure for the job.
    if (!sampler) throw std::runtime_error("Structured output grammar was rejected by the runtime");
    return sampler;
}
