#pragma once
#include "sampling.hpp"

// Mask-only probe for the visual grammar tests: owns the grammar, masks before any probability filter and fails explicitly
// if no finite candidate survives. Production sampling uses grammar_after_sampling instead (grammar-after-sampling.hpp).
Sampler guarded_grammar(Sampler grammar);
