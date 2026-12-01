#pragma once
#include <string>

// GBNF rules for an optional reasoning block: `thought` ends at the first exact </think>, then `continuation` must follow
// (with its own leading whitespace). Defines `ws` too, so callers must not define it again. The continuation name is a-z only.
std::string thought_grammar(const std::string &continuation);
