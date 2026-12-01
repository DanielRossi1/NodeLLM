// Host checks for repeated-output detection, with the two loops observed on MiniCPM5 as regressions.
#include "loop-guard.hpp"
#include "token-span-guard.hpp"
#include <cstdio>
#include <cstdlib>
#include <map>
#include <sstream>
#include <string>
#include <vector>

static void expect(bool condition, const char *message) {
    if (!condition) { std::fprintf(stderr, "Loop guard check failed: %s\n", message); std::exit(1); }
}
static int lines_until_loop(LoopGuard &guard, const std::string &text) {
    int lines = 0;
    for (size_t index = 0; index < text.size(); ++index) {
        if (text[index] == '\n') ++lines;
        if (guard.observe(&text[index], 1)) return lines;
    }
    return -1;
}
static std::string repeat(const std::string &block, int times) { std::string out; while (times-- > 0) out += block; return out; }

// Token-level checks: words stand in for tokens (one id per distinct word), so spans are exact word sequences.
static std::vector<int32_t> to_tokens(const std::string &text, std::map<std::string, int32_t> &ids) {
    std::vector<int32_t> tokens; std::istringstream words(text); std::string word;
    while (words >> word) { auto found = ids.emplace(word, static_cast<int32_t>(ids.size())).first; tokens.push_back(found->second); }
    return tokens;
}
// Index (1-based count of tokens) at which the span guard first fires, or -1.
static int tokens_until_span(const std::string &text) {
    std::map<std::string, int32_t> ids; TokenSpanGuard guard; const auto tokens = to_tokens(text, ids);
    for (size_t index = 0; index < tokens.size(); ++index) if (guard.observe(tokens[index])) return static_cast<int>(index + 1);
    return -1;
}
static std::string distinct_words(int count, const std::string &prefix) {
    std::string out; for (int index = 0; index < count; ++index) out += prefix + std::to_string(index) + " ";
    return out;
}
static void token_span_checks() {
    const std::string sentence = "We need to ensure that the code is in a single block today.";  // 13 words
    expect(tokens_until_span(distinct_words(60, "w") + repeat(sentence + " ", 3)) == -1, "sentence three times is not yet a loop");
    const int fired = tokens_until_span(distinct_words(60, "w") + repeat(sentence + " ", 4));
    expect(fired == 60 + 4 * 13, "sentence repeated four times inside a paragraph fires on its last word");
    const std::string clause = repeat("alpha beta gamma delta epsilon zeta eta theta iota kappa lambda mu ", 1);  // 12 words
    expect(tokens_until_span(distinct_words(40, "x") + repeat(clause, 3)) == -1, "12-word span is not a loop after three copies");
    expect(tokens_until_span(distinct_words(40, "x") + repeat(clause, 4)) == 40 + 48, "12-word span fires on fourth copy");
    std::string long_clause; for (int index = 0; index < 30; ++index) long_clause += "step" + std::to_string(index) + " ";
    expect(tokens_until_span(distinct_words(40, "y") + repeat(long_clause, 3)) == 40 + 90, "30-word span fires on third copy");
    std::string code; for (int index = 0; index < 300; ++index) code += "assert f(" + std::to_string(index) + ") == " + std::to_string(index * 2) + "\n";
    expect(tokens_until_span(code) == -1, "assert variants with changing numbers are not a loop");
    expect(tokens_until_span(repeat("    }\n", 200)) == -1, "one repeated short line is not a loop");
    expect(tokens_until_span(repeat("    ],\n", 60)) == -1, "repeated short closer lines are not a loop");
    std::string table; for (int index = 0; index < 40; ++index) table += "| row" + std::to_string(index) + " | value | ok |\n";
    expect(tokens_until_span(table) == -1, "distinct table rows are not a loop");
    expect(tokens_until_span(repeat("| --- | --- | --- |\n", 10)) == -1, "identical separator rows are not a loop");
    std::string numbered; for (int index = 1; index <= 40; ++index) numbered += std::to_string(index) + ". Check the value of item " + std::to_string(index) + " carefully.\n";
    expect(tokens_until_span(numbered) == -1, "numbered list with distinct items is not a loop");
    TokenSpanGuard guard; std::map<std::string, int32_t> ids; const auto tokens = to_tokens(repeat(sentence + " ", 4), ids);
    bool fired_before_reset = false;
    for (const auto token : tokens) fired_before_reset = fired_before_reset || guard.observe(token);
    expect(fired_before_reset, "span guard fires before reset");
    guard.reset();
    expect(guard.observe(tokens[0]) == false && guard.observe(tokens[1]) == false, "reset forgets the span history");
}

int main() {
    LoopGuard sentence;  // reasoning loop: one sentence 261 times, separated by blank lines
    expect(lines_until_loop(sentence, repeat("We need to ensure that the code is in a single block.\n\n", 261)) == 15,
           "single repeated sentence stops at its 8th occurrence");
    LoopGuard comments;  // answer loop: four comment lines ~70 times
    const std::string block = "    // Let's just write the function.\n    // We'll use a state machine.\n    // This is a simplified version.\n    // Let's implement it.\n\n";
    expect(lines_until_loop(comments, "function parseCSV(text) {\n" + repeat(block, 70)) > 0, "four-line block is detected");
    LoopGuard early; expect(lines_until_loop(early, repeat(block, 4)) == -1, "four repetitions are still allowed");

    // Ordinary code and text repeat short lines or a few long ones: never a loop.
    LoopGuard code;
    std::string program;
    for (int index = 0; index < 40; ++index) program += "  if (x == " + std::to_string(index) + ") {\n    total += x;\n  }\n";
    program += repeat("}\n", 20) + repeat("print('PASS')\n", 6) + repeat("    ],\n", 30);
    expect(lines_until_loop(code, program) == -1, "short or varying lines are not loops");
    LoopGuard table; expect(lines_until_loop(table, repeat("| --- | --- | --- | --- | --- | --- | --- |\n", 3)) == -1, "a few long identical rows are fine");

    // Pieces split anywhere, carriage returns and indentation do not hide a loop; reset clears history.
    LoopGuard split; const std::string line = "  The answer is still being prepared right now.\r\n"; int found = -1, lines = 0;
    for (int index = 0; index < 10 && found < 0; ++index)
        for (size_t at = 0; at < line.size(); at += 3) { const auto part = line.substr(at, 3); if (part.find('\n') != std::string::npos) ++lines; if (split.observe(part.data(), part.size())) { found = lines; break; } }
    expect(found == 8, "split pieces with CRLF");
    split.reset(); expect(lines_until_loop(split, repeat(line, 7)) == -1, "reset forgets earlier lines");
    token_span_checks();
    std::puts("Loop guard checks passed: observed reasoning and answer loops, ordinary code, tables, split pieces, reset, and token spans");
}
