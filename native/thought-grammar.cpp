#include "thought-grammar.hpp"
#include <stdexcept>

std::string thought_grammar(const std::string &continuation) {
    if (continuation.empty() || continuation.find_first_not_of("abcdefghijklmnopqrstuvwxyz") != std::string::npos)
        throw std::runtime_error("Invalid grammar continuation rule");
    // A DFA recognizes the first exact </think>, including overlapping '<' prefixes.
    // Injected reasoning-budget closure follows the same path as model-generated closure.
    std::string text = R"gbnf(
thought ::= [^<]* "<" lt
lt ::= "<" lt | "/" slash | [^</] thought
slash ::= "<" lt | "t" t | [^<t] thought
t ::= "<" lt | "h" h | [^<h] thought
h ::= "<" lt | "i" i | [^<i] thought
i ::= "<" lt | "n" n | [^<n] thought
n ::= "<" lt | "k" k | [^<k] thought
k ::= ">" ws CONTINUATION | "<" lt | [^<>] thought
ws ::= [ \t\n\r]{0,16}
)gbnf";
    const std::string marker = "CONTINUATION";
    text.replace(text.find(marker), marker.size(), continuation);
    return text;
}
