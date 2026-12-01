// Runtime-free check of the shared reasoning-block rules: the continuation name is substituted, the placeholder never
// survives, `ws` is defined once, and invalid continuation names are refused. Parser acceptance is checked by the
// vocabulary-only tests (structured-grammar-tests, visual-grammar-tests).
#include "thought-grammar.hpp"
#include <cstdio>
#include <cstdlib>
#include <stdexcept>
#include <string>

static void expect(bool condition, const char *message) {
    if (!condition) { std::fprintf(stderr, "FAILED: %s\n", message); std::exit(1); }
}

static size_t count(const std::string &text, const std::string &needle) {
    size_t total = 0;
    for (size_t at = text.find(needle); at != std::string::npos; at = text.find(needle, at + needle.size())) ++total;
    return total;
}

int main() {
    const auto answer = thought_grammar("answer");
    expect(answer.find("k ::= \">\" ws answer | \"<\" lt | [^<>] thought") != std::string::npos, "closing rule names the continuation");
    expect(answer.find("CONTINUATION") == std::string::npos, "placeholder is substituted");
    expect(count(answer, "ws ::= ") == 1, "ws is defined exactly once");
    expect(count(answer, "thought ::= ") == 1 && count(answer, "lt ::= ") == 1, "DFA rules are defined once");
    expect(thought_grammar("artifact").find("k ::= \">\" ws artifact") != std::string::npos, "visual continuation kept");
    for (const char *bad : {"", "Answer", "a-b", "a b", "a1"}) {
        bool refused = false;
        try { thought_grammar(bad); } catch (const std::runtime_error &) { refused = true; }
        expect(refused, "invalid continuation names are refused");
    }
    std::puts("thought grammar checks passed");
    return 0;
}
