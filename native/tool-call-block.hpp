#pragma once
// Pure: the logit biases that stop one turn from opening a tool call. The tokenizer is injected, so host tests need no llama.
#include <cmath>
#include <cstddef>
#include <cstdint>
#include <functional>
#include <string>
#include <vector>

struct TokenBias {
    int32_t token;
    float bias;
};

using Tokenizer = std::function<std::vector<int32_t>(const std::string &)>;

/**
 * A call opening that is exactly one token is banned with -infinity for the turn. Any other opening (empty, or several
 * tokens) yields no bias: the turn then runs unchanged, because a partial ban could block ordinary text.
 */
inline std::vector<TokenBias> tool_call_biases(const std::string &opening, const Tokenizer &tokenize) {
    if (opening.empty()) return {};
    const std::vector<int32_t> tokens = tokenize(opening);
    if (tokens.size() != 1) return {};
    return {TokenBias{tokens[0], -INFINITY}};
}

/**
 * The openings are newline-separated (no opening contains one); each one is judged alone by [tool_call_biases].
 * Multi-token openings add no bias, so a partial sequence can never block ordinary text.
 */
inline std::vector<TokenBias> tool_call_biases_all(const std::string &joined, const Tokenizer &tokenize) {
    std::vector<TokenBias> all;
    std::size_t begin = 0;
    while (true) {
        const std::size_t end = joined.find('\n', begin);
        for (const auto &bias : tool_call_biases(joined.substr(begin, end == std::string::npos ? std::string::npos : end - begin), tokenize)) all.push_back(bias);
        if (end == std::string::npos) return all;
        begin = end + 1;
    }
}
