#include "visual-grammar.hpp"
#include "thought-grammar.hpp"
#include <stdexcept>

std::string visual_grammar(int format, bool prefilled_reasoning) {
    if (format != 1 && format != 2) throw std::runtime_error("Invalid internal visual format");
    const std::string kind = format == 1 ? "chart" : "diagram";
    std::string grammar = prefilled_reasoning ? "root ::= thought\n" : "root ::= ws (artifact | \"<think>\" thought)\n";
    grammar += "artifact ::= \"```" + kind + "\\n\" json \"\\n```\" ws\n";
    grammar += thought_grammar("artifact");
    grammar += R"gbnf(
char ::= [^"\\\x00-\x1f\uD800-\uDFFF] | "\\" (["\\/bfnrt] | unicode)
unicode ::= "u" ([0-9a-cA-C] hex{3} | [dD] [0-7] hex{2} | [e-fE-F] hex{3} | [dD] [89aAbB] hex{2} "\\u" [dD] [c-fC-F] hex{2})
hex ::= [0-9a-fA-F]
title ::= "\"" char{0,120} "\"" ws
short ::= "\"" char{0,40} "\"" ws
unit ::= "\"" char{0,64} "\"" ws
label ::= "\"" char{0,60} "\"" ws
edge-label ::= "\"" char{0,30} "\"" ws
id ::= "\"" char{1,40} "\"" ws
number ::= "-"? ("0" | [1-9] [0-9]*) ("." [0-9]+)? ([eE] [+-]? [0-9]+)? ws
value ::= number | "null" ws
values ::= "[" ws value ("," ws value){0,59} "]" ws
strings ::= "[" ws short ("," ws short){0,59} "]" ws
)gbnf";
    grammar += format == 1 ? R"gbnf(
json ::= "{" ws "\"type\":" ws ("\"bar\"" | "\"line\"" | "\"pie\"") ws ",\"title\":" ws title ",\"x\":" ws strings ",\"series\":" ws series ",\"unit\":" ws unit "}" ws
series ::= "[" ws item ("," ws item){0,5} "]" ws
item ::= "{" ws "\"name\":" ws short ",\"values\":" ws values "}" ws
)gbnf" : R"gbnf(
json ::= "{" ws "\"title\":" ws title ",\"direction\":" ws ("\"TB\"" | "\"LR\"") ws ",\"nodes\":" ws nodes ",\"edges\":" ws edges "}" ws
nodes ::= "[" ws node ("," ws node){0,39} "]" ws
node ::= "{" ws "\"id\":" ws id ",\"label\":" ws label ",\"shape\":" ws ("\"box\"" | "\"round\"" | "\"diamond\"") ws "}" ws
edges ::= "[" ws (edge ("," ws edge){0,79})? "]" ws
edge ::= "{" ws "\"from\":" ws id ",\"to\":" ws id ",\"label\":" ws edge-label "}" ws
)gbnf";
    return grammar;
}

Sampler make_visual_grammar(const llama_vocab *vocab, int format, bool prefilled_reasoning) {
    const auto grammar = visual_grammar(format, prefilled_reasoning);
    Sampler sampler(llama_sampler_init_grammar(vocab, grammar.c_str(), "root"), llama_sampler_free);
    if (!sampler) throw std::runtime_error("Unable to initialize structured visual output");
    return sampler;
}
