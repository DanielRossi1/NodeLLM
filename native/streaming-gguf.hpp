#pragma once
#include "streaming-layout.hpp"
#include <string>
#include <vector>

/** Absolute file ranges of every tensor, read from the GGUF header only (no tensor data is loaded). Throws on failure. */
std::vector<NamedRange> read_tensor_ranges(const std::string &path);
