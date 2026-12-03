#include "devices.hpp"

#include "ggml-backend.h"

namespace prof {

static const char * type_name(enum ggml_backend_dev_type t) {
    switch (t) {
        case GGML_BACKEND_DEVICE_TYPE_CPU:   return "CPU";
        case GGML_BACKEND_DEVICE_TYPE_GPU:   return "GPU";
        case GGML_BACKEND_DEVICE_TYPE_IGPU:  return "IGPU";
        case GGML_BACKEND_DEVICE_TYPE_ACCEL: return "ACCEL";
        default:                             return "OTHER";
    }
}

std::vector<DeviceInfo> list_devices() {
    std::vector<DeviceInfo> r;
    for (size_t i = 0; i < ggml_backend_dev_count(); ++i) {
        ggml_backend_dev_t d = ggml_backend_dev_get(i);
        DeviceInfo x;
        x.name = ggml_backend_dev_name(d);
        x.description = ggml_backend_dev_description(d);
        x.type = type_name(ggml_backend_dev_type(d));
        size_t fr = 0, tot = 0;
        ggml_backend_dev_memory(d, &fr, &tot);
        x.mem_free = fr;
        x.mem_total = tot;
        r.push_back(x);
    }
    return r;
}

}  // namespace prof
