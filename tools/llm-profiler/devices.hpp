#pragma once
#include <vector>

#include "results.hpp"

namespace prof {
std::vector<DeviceInfo> list_devices();  // call after ggml_backend_load_all()
}
