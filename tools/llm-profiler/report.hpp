#pragma once
#include <string>
#include <vector>

#include "results.hpp"
#include "sampler.hpp"

namespace prof {

extern const char * const kOpTimingNote;

std::string to_json(const Results & r, const Sampler & s);
std::string to_text(const Results & r, const Sampler & s);

}  // namespace prof
