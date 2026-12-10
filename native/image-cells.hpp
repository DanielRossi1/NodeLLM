#pragma once
// The KV cells of an image prompt, chunk by chunk: text tokens and image placeholders (image-prefix.hpp).
#include "image-prefix.hpp"
#include "image-prompt.hpp"

CellPrompt describe_cells(const ImagePrompt &prompt);
