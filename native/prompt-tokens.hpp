#pragma once
#include "engine.hpp"

struct MeasuredPrompt { std::string text; std::vector<llama_token> tokens; bool fallback = false; };
/** Renders and tokenizes one prompt with the same isolation rules for counting and generation. */
MeasuredPrompt measure_prompt(Engine &engine, const std::vector<std::string> &roles,
                              const std::vector<std::string> &contents,
                              const std::string &tools_json, bool thinking);
/** Tokenizes raw client text as untrusted: no special parsing, user-defined markers split out (see PromptSpans). */
std::vector<llama_token> tokenize_untrusted(Engine &engine, const std::string &text, bool add_special);
/** Text of the tokens with control tokens rendered as nothing; throws for ids outside the vocabulary. */
std::string detokenize_visible(const Engine &engine, const std::vector<llama_token> &tokens);
