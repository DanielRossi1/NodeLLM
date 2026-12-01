// Regression (24 November, phone): a greeting called skills.read. A SHORT turn bans the call opening when it is one token.
#include "tool-call-block.hpp"
#include <cassert>
#include <cmath>
#include <cstdio>
#include <map>

int main() {
    // Fake vocab: "<tool_call>" is one special token; "<function=" and "<tool_call>x" are several tokens.
    const std::map<std::string, std::vector<int32_t>> vocab = {
        {"<tool_call>", {151657}}, {"<function=", {27, 1234, 61}}, {"<tool_call>x", {151657, 87}}, {"", {}}};
    int calls = 0;
    const Tokenizer tokenize = [&](const std::string &text) {
        ++calls;
        const auto found = vocab.find(text);
        return found == vocab.end() ? std::vector<int32_t>{} : found->second;
    };

    const auto single = tool_call_biases("<tool_call>", tokenize);
    assert(single.size() == 1 && single[0].token == 151657);
    assert(std::isinf(single[0].bias) && single[0].bias < 0);
    assert(calls == 1);

    assert(tool_call_biases("<function=", tokenize).empty());
    assert(tool_call_biases("<tool_call>x", tokenize).empty());
    assert(calls == 3);
    assert(tool_call_biases("", tokenize).empty());
    assert(calls == 3);  // an empty opening is never tokenized

    // Regression: a SHORT turn must ban every opening the parser accepts; only one-token openings can be banned.
    const auto list = tool_call_biases_all("<tool_call>\n<function=", tokenize);
    assert(list.size() == 1 && list[0].token == 151657 && std::isinf(list[0].bias));
    const auto reversed = tool_call_biases_all("<function=\n<tool_call>", tokenize);
    assert(reversed.size() == 1 && reversed[0].token == 151657);
    assert(tool_call_biases_all("<function=", tokenize).empty());
    assert(tool_call_biases_all("", tokenize).empty());
    assert(tool_call_biases_all("<tool_call>\n<tool_call>x", tokenize).size() == 1);

    std::puts("Tool call block checks passed: a one-token opening is banned at -infinity; multi-token and empty openings add no bias; joined openings ban each one-token opening");
    return 0;
}
