#pragma once
// Cheap checks on a projector (mmproj) path before mtmd opens it; no llama or mtmd dependency.
#include <cstdint>
#include <string>

/** True when [path] is a regular file with a GGUF magic that mtmd may open; [reason] explains a refusal and [bytes] its size. Never throws. */
bool projector_file_usable(const std::string &path, std::string &reason, uint64_t &bytes);
