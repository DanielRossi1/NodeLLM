#pragma once
#include "engine.hpp"

/** Markers of the loaded model's vocabulary, read once per engine (a model load creates a new engine). */
const PromptControls &cached_controls(Engine &engine);
