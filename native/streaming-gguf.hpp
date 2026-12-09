#pragma once
#include "streaming-layout.hpp"
#include <string>
#include <vector>

/** Absolute file ranges of every tensor, read from the GGUF header only (no tensor data is loaded). Throws on failure. */
std::vector<NamedRange> read_tensor_ranges(const std::string &path);
/** Blocks the decoded graph runs: "<arch>.block_count" minus "<arch>.nextn_predict_layers", as llama.cpp reads them. -1 when unknown. */
int64_t read_graph_block_count(const std::string &path);
/** True when "<arch>.num_loops" > 1: the graph runs every block more than once per token (nanbeige), which block streaming cannot serve. */
bool graph_repeats_blocks(const std::string &path);
/** read_tensor_ranges without the blocks the graph does not run (see without_unused_blocks). */
std::vector<NamedRange> read_graph_tensor_ranges(const std::string &path);
