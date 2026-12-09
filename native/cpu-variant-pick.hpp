#pragma once
// Choice among the packaged ggml CPU variants, by each variant's own ggml_backend_score (0 = unusable, <0 = not loadable).
#include <string>

/** True when ([score], [library]) beats the current best. Higher score wins; equal positive scores (two variants the
 *  processor supports equally) resolve to the lexicographically smaller library name, so the pick never depends on the
 *  order the package manager listed the files in. */
inline bool prefers_cpu_variant(int score, const std::string &library, int best_score, const std::string &best) {
    return score > best_score || (score > 0 && score == best_score && library < best);
}
